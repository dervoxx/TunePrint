"""Windows local mixed E2E. Requires Android SDK emulator, Chrome, Java, Python Playwright.
Start exactly one emulator or set ANDROID_SERIAL. Warm Gradle dependencies for offline builds.
The fixture build, account database and package are isolated from the ordinary app.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from urllib.parse import urlsplit, parse_qs
from base64 import urlsafe_b64encode
from hashlib import sha256
from http.client import HTTPConnection
from queue import Queue
from urllib.parse import urlencode
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import tempfile
import time
import urllib.request
import wave
import xml.etree.ElementTree as ET
from contextlib import ExitStack

from playwright.sync_api import sync_playwright, expect

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "pl.tuneprint.auditmixed"
TITLE = "Audit Song"
NAMES = ["AuditHost", "AuditWeb", "AuditAndroid"]


class Rankings(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # Callback and authorization URLs contain single-use credentials.

    def reply(self, payload):
        body = json.dumps(payload).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def authorize(self, query):
        callback = self.server.base + "/api/statsfm/connect/callback"
        if (query.get("client_id") != ["audit"] or query.get("redirect_uri") != [callback]
                or query.get("response_type") != ["code"] or query.get("code_challenge_method") != ["S256"]
                or not re.fullmatch(r"[A-Za-z0-9_-]{43}", query.get("code_challenge", [""])[0])):
            return self.send_error(400)
        name = self.server.identities.get(timeout=10)
        code = secrets.token_urlsafe()
        self.server.codes[code] = name, query["code_challenge"][0]
        connection = HTTPConnection(urlsplit(callback).netloc, timeout=15)
        try:
            connection.request("GET", urlsplit(callback).path + "?" + urlencode(dict(state=query["state"][0], code=code)))
            result = connection.getresponse()
            link = result.getheader("Location", "")
            if result.status != 303:
                return self.send_error(502)
        finally:
            connection.close()
        path = "/api/statsfm/connect/return" if name == NAMES[2] else "/"
        prefix = "https://tuneprint.mliczek.com" + path + "#statsfm-claim="
        if not link.startswith(prefix) or not re.fullmatch(r"[A-Za-z0-9_-]{43}", link[len(prefix):]):
            return self.send_error(502)
        if name == NAMES[2]:
            self.server.android_links.put(link)
            return self.reply({"ok": True})
        self.send_response(302)
        self.send_header("Location", self.server.base + "/#" + urlsplit(link).fragment)
        self.end_headers()

    def do_POST(self):
        if self.path != "/token":
            return self.send_error(404)
        form = parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode())
        entry = self.server.codes.pop(form.get("code", [""])[0], None)
        verifier = form.get("code_verifier", [""])[0]
        challenge = urlsafe_b64encode(sha256(verifier.encode()).digest()).decode().rstrip("=")
        if (not entry or challenge != entry[1] or form.get("grant_type") != ["authorization_code"]
                or form.get("client_id") != ["audit"]
                or form.get("redirect_uri") != [self.server.base + "/api/statsfm/connect/callback"]):
            return self.send_error(400)
        token = secrets.token_urlsafe()
        self.server.tokens["Bearer " + token] = entry[0]
        self.reply({"access_token": token, "token_type": "Bearer"})

    def do_GET(self):
        url = urlsplit(self.path)
        query = parse_qs(url.query)
        if url.path == "/authorize":
            return self.authorize(query)
        if url.path == "/me":
            name = self.server.tokens.pop(self.headers.get("Authorization"), None)
            if not name:
                return self.send_error(401)
            return self.reply({"item": {"id": name, "displayName": name,
                                        "spotifyAuth": {"platformUserId": "spotify-" + name}}})
        handle = url.path.split("/")
        period = query.get("range", [""])[0]
        if (len(handle) != 7 or handle[1:4] != ["api", "v1", "users"] or
                handle[4] not in NAMES or handle[5:] != ["top", "tracks"] or
                period not in {"weeks", "months", "lifetime"} or
                query.get("limit") != ["50"] or query.get("offset") != ["0"]):
            self.send_error(404)
            return
        self.server.seen.add((handle[4], period))
        body = json.dumps({"items": [{"track": {"id": 12345, "name": TITLE,
                           "artists": [{"name": "Audit Band"}]}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def snapshot(folder):
    for src in ROOT.iterdir():
        if src.name in {"composeApp", "shared", "server", "gradle", "kotlin-js-store"}:
            shutil.copytree(src, folder/src.name, dirs_exist_ok=True, ignore=shutil.ignore_patterns("build", ".gradle"))
        elif src.suffix in {".kts", ".properties"} and src.name != "local.properties" or src.name == "gradlew.bat":
            shutil.copy2(src, folder)

    sdk = os.environ.get("ANDROID_HOME", str(Path(os.environ["LOCALAPPDATA"])/"Android/Sdk"))
    (folder/"local.properties").write_text("sdk.dir="+Path(sdk).as_posix()+"\n")


def replace(file, old, new):
    source = file.read_text(encoding="utf-8")
    if source.count(old) != 1:
        raise ValueError(f"Fixture insertion point changed in {file.name}: {old}")
    file.write_text(source.replace(old, new), encoding="utf-8")


def fixtures(folder, port, upstream):
    android = folder/"composeApp/src/androidMain/kotlin/pl/tuneprint"
    game = android/"OnlineGame.kt"
    replace(folder/"composeApp/build.gradle.kts", 'applicationId = "pl.tuneprint"', f'applicationId = "{PACKAGE}"')
    replace(game, 'wss://tuneprint.mliczek.com/game', f'ws://127.0.0.1:{port}/game')
    for filename, endpoint in [
                               ("StatsFmConnect.kt", '/api/statsfm/connect/"'),
                               ("PlayerAccount.kt", '/api/account"'), ("StatsFmTopTracks.kt", "/api/statsfm/tracks")]:
        replace(android/filename, "https://tuneprint.mliczek.com"+endpoint, f"http://127.0.0.1:{port}"+endpoint)
    replace(folder/"server/src/main/kotlin/pl/tuneprint/server/StatsFm.kt",
            "https://api.stats.fm/api/", f"http://127.0.0.1:{upstream}/api/")
    provider = f"http://127.0.0.1:{upstream}"
    server = folder/"server/src/main/kotlin/pl/tuneprint/server"
    replace(server/"StatsFmConnect.kt", "https://tuneprint.mliczek.com/api/statsfm/connect/callback",
            f"http://127.0.0.1:{port}/api/statsfm/connect/callback")
    endpoints = ", ".join(f'java.net.URI("{provider}/{path}")' for path in ("authorize", "token", "me"))
    replace(server/"Server.kt", "statsFmConnectRoutes(games.accounts)",
            f'statsFmConnectRoutes(games.accounts, StatsFmOAuth({endpoints}, "audit"))')
    replace(android/"StatsFmConnect.kt", "!url.isHttps", f'url.toString().substringBefore("?") != "{provider}/authorize"')
    replace(folder/"server/src/main/resources/web/statsfm-connect.js", "url.protocol!=='https:'",
            f"url.origin+url.pathname!=='{provider}/authorize'")
    preview = folder/"composeApp/src/androidMain/assets/audit.wav"
    preview.parent.mkdir(parents=True,exist_ok=True)
    with wave.open(str(preview), "wb") as audio:
        audio.setparams((1,2,8000,0,"NONE","not compressed"))
        audio.writeframes(bytes(2*8000*16))
    replace(game, 'import okhttp3.OkHttpClient', 'import okhttp3.OkHttpClient\nimport okhttp3.ResponseBody.Companion.toResponseBody')
    replace(game, '.pingInterval(5, TimeUnit.SECONDS)', ''' .addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host == "fixture.mzstatic.com") {
                Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .body(application.assets.open("audit.wav").use { it.readBytes() }.toResponseBody()).build()
            } else chain.proceed(req)
        }.pingInterval(5, TimeUnit.SECONDS)''')
    replace(game, '.dns(TunePrintDns())', '.dns(object : okhttp3.Dns { override fun lookup(hostname: String): List<java.net.InetAddress> { if (hostname != "127.0.0.1") throw java.net.UnknownHostException(hostname); return java.net.InetAddress.getAllByName(hostname).toList() } })')
    replace(folder/"server/src/main/kotlin/pl/tuneprint/server/Server.kt", '{ gameServer() }', '''{
        gameServer(apple = AppleCatalog { t ->
            Recording("apple-12345", t.title, t.artists.first(), "https://fixture.mzstatic.com/audit.m4a")
        })
    }''')


def run(folder, upstream):
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    gradle_flags = ["--offline","--max-workers=2"]
    wasm = ":composeApp:wasmJsBrowserDistribution"
    subprocess.run([str(ROOT/"gradlew.bat"),*gradle_flags,wasm],cwd=ROOT,check=True)
    snapshot(folder)
    dist = Path("composeApp/build/dist/wasmJs/productionExecutable")
    shutil.copytree(ROOT/dist,folder/dist,dirs_exist_ok=True)
    fixtures(folder, port, upstream.server_port)
    subprocess.run([str(folder/"gradlew.bat"),*gradle_flags,":composeApp:assembleDebug",
                    ":server:installDist","-x",wasm],cwd=folder,check=True)
    upstream.base = f"http://127.0.0.1:{port}"
    play(folder,port,upstream)
    assert upstream.seen == {(name, period) for name in NAMES for period in ("weeks","months","lifetime")}, upstream.seen
    print("PASS Android emulator + two Chrome sessions: stats.fm PKCE login, three ranking periods per player, round results, podium and account stats")


def play(folder,port,upstream):
    base = f"http://127.0.0.1:{port}"
    sdk = os.environ.get("ANDROID_HOME", str(Path(os.environ["LOCALAPPDATA"])/"Android/Sdk"))
    adb = [str(Path(sdk)/"platform-tools/adb.exe")]
    serial = os.environ.get("ANDROID_SERIAL") or subprocess.check_output(adb+["get-serialno"], text=True).strip()
    if not re.fullmatch(r"emulator-\d+", serial):
        raise RuntimeError("Select a local Android emulator")
    adb += ["-s", serial]

    def device(*args, **kwargs):
        return subprocess.check_output(adb+list(args), timeout=30, **kwargs)

    def android_text(text, click=False, timeout=45):
        deadline = time.monotonic()+timeout
        seen = []
        while time.monotonic()<deadline:
            output = device("shell", "uiautomator", "dump", "/sdcard/tp-mixed.xml")
            if b"dumped to" not in output:
                time.sleep(.4)
                continue
            data = device("shell", "cat", "/sdcard/tp-mixed.xml")
            seen = []
            for n in ET.fromstring(data).iter("node"):
                label = n.get("text") or n.get("content-desc") or ""
                seen.append(label)
                if text.casefold() == label.casefold():
                    if click:
                        x,y,r,b = map(int,re.findall(r"\d+", n.get("bounds")))
                        device("shell","input","tap",str((x+r)//2),str((y+b)//2))
                    return
        raise AssertionError(f"Android missing {text}: {[t for t in seen if t]}")

    provider = f"http://127.0.0.1:{upstream.server_port}"
    file = folder/"accounts.json"
    with ExitStack() as stack:
        server = subprocess.Popen(["java","-cp",str(folder/"server/build/install/server/lib/*"),"pl.tuneprint.server.ServerKt"],
            env=dict(os.environ,PORT=str(port),HOST="127.0.0.1",TUNEPRINT_ACCOUNTS_FILE=str(file)))
        stack.callback(lambda: (server.terminate(), server.wait(timeout=10)))
        for _ in range(100):
            try:
                with urllib.request.urlopen(base,timeout=1): break
            except OSError: time.sleep(.2)
        else: raise RuntimeError("Local backend did not start")
        device("reverse",f"tcp:{port}",f"tcp:{port}")
        stack.callback(device,"reverse","--remove",f"tcp:{port}")
        apk, = folder.glob("composeApp/build/outputs/apk/debug/*.apk")
        if device("shell", "pm", "path", PACKAGE).strip():
            raise RuntimeError("The test package already exists on this emulator")
        device("install",str(apk))
        stack.callback(device,"uninstall",PACKAGE)
        stack.callback(device,"shell","rm","-f","/sdcard/tp-mixed.xml")
        device("shell","input","keyevent","KEYCODE_WAKEUP")
        device("shell","wm","dismiss-keyguard")
        device("shell","am","start","-W","-n",PACKAGE+"/pl.tuneprint.MainActivity")
        provider_port = f"tcp:{upstream.server_port}"
        device("reverse",provider_port,provider_port)
        stack.callback(device,"reverse","--remove",provider_port)
        upstream.identities.put(NAMES[2])
        android_text("Połącz ze stats.fm", True)
        link = upstream.android_links.get(timeout=45)
        result = device("shell","am","start","-W","-a","android.intent.action.VIEW","-d",link,"-p",PACKAGE)
        if b"Status: ok" not in result:
            raise RuntimeError("Android did not resolve the return link to the test package")
        pw = stack.enter_context(sync_playwright())
        browser = pw.chromium.launch(executable_path=str(Path(os.environ["PROGRAMFILES"])/"Google/Chrome/Application/chrome.exe"))
        stack.callback(browser.close)
        pages = []
        errors = []
        for i in range(2):
            ctx = browser.new_context()
            ctx.route("**/*",lambda r:r.continue_() if r.request.url.startswith((base+"/",provider+"/")) else r.abort())
            ctx.route("https://fixture.mzstatic.com/**",lambda r:r.fulfill(
                path=folder/"composeApp/src/androidMain/assets/audit.wav",content_type="audio/wav",
                headers={"Access-Control-Allow-Origin":"*"}))
            page = ctx.new_page()
            page.on("pageerror",lambda e:errors.append(str(e)))
            page.goto(base)
            upstream.identities.put(NAMES[i])
            page.locator("#verified-connect").click()
            expect(page.locator("#nick")).to_have_value(NAMES[i], timeout=30000)
            pages.append(page)
        print("Two authenticated Chrome sessions ready",flush=True)
        host, guest = pages
        host.locator("#create").click()
        code = host.locator("#room-code").inner_text().split()[-1]
        guest.locator("#list").click()
        guest.locator("#code").fill(code)
        guest.locator("#join").click()
        android_text("Dołącz do pokoju",True)
        android_text(NAMES[0],True)
        expect(host.locator("#view")).to_contain_text(NAMES[2])
        host.locator("#settings").click()
        host.locator("input[name=mode][value=TITLE]").check()
        host.locator("#lobby-settings [data-dismiss-dialog]").first.click()
        print("Three clients in lobby",flush=True)
        host.locator("#start").click()
        for page in pages:
            page.locator("#answer").fill(TITLE)
            page.locator("#guess button").click()
        # Android takes the timeout path. Every authenticated seat receives the same result.
        for page in pages:
            expect(page.get_by_text("Wyniki rundy",exact=True)).to_be_visible(timeout=35000)
            expect(page.locator(".track-card")).to_contain_text(TITLE)
        android_text("Wyniki rundy")
        print("Final round results on all clients",flush=True)
        for page in pages:
            page.locator("#ready").click()
        android_text("Dalej",True)
        for page in pages:
            expect(page.get_by_role("heading",name="Podium")).to_be_visible(timeout=45000)
            for name in NAMES:
                expect(page.locator(".podium .place").filter(has_text=name)).to_have_count(1)
            expect(page.locator("#compose-podium.rendered canvas")).to_be_visible(timeout=30000)
        android_text("Podium")
        profiles = [v["profile"] for v in json.loads(file.read_text(encoding="utf8")).values()]
        by_source = {profile["verifiedStatsFmSource"]: profile for profile in profiles}
        assert len(profiles) == 3 and set(by_source) == set(NAMES)
        for i, name in enumerate(NAMES):
            stats = by_source[name]["stats"]
            assert (stats["games"],stats["rounds"],stats["guessed"]) == (1,1,int(i<2)), stats
        assert not errors,errors


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="tp-mixed-",ignore_cleanup_errors=True) as tmp:
        with ThreadingHTTPServer(("127.0.0.1", 0), Rankings) as upstream:
            upstream.identities = Queue()
            upstream.android_links = Queue()
            upstream.codes = {}
            upstream.tokens = {}
            upstream.seen = set()
            Thread(target=upstream.serve_forever, daemon=True).start()
            try:
                run(Path(tmp), upstream)
            finally:
                upstream.shutdown()
