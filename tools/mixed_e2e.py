"""Windows local mixed E2E. Requires Android SDK emulator, Chrome, Java, Python Playwright.
Start exactly one emulator or set ANDROID_SERIAL. Warm Gradle dependencies for offline builds.
The fixture build, account database and package are isolated from the ordinary app.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from urllib.parse import urlsplit, parse_qs
import json
import os
from pathlib import Path
import re
import shutil
import secrets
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

    def do_POST(self):
        if self.path != "/token":
            return self.send_error(404)
        params = parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode())
        code = params.get("code", [""])[0]
        if params.get("grant_type") == ["refresh_token"]:
            assert params["refresh_token"] == ["fixture-refresh"]
            return self.reply({"access_token": "fixture-spotify"})
        name = self.server.codes.pop(code, None)
        if not name:
            return self.send_error(401)
        self.reply({"access_token": name, "refresh_token": "fixture-refresh"})

    def do_GET(self):
        url = urlsplit(self.path)
        query = parse_qs(url.query)
        if url.path == "/authorize":
            callback = query["redirect_uri"][0]
            assert callback.startswith(self.server.base + "/api/login/")
            code = secrets.token_urlsafe()
            self.server.codes[code] = self.server.current
            self.send_response(302)
            self.send_header("Location", callback + "?state=" + query["state"][0] + "&code=" + code)
            self.end_headers()
            return
        if url.path == "/me":
            name = self.headers["Authorization"].split()[1]
            return self.reply({"sub": name, "id": name, "name": name})
        if url.path == "/spotify-top":
            if "time_range" in query:
                period = {"short_term":"weeks","medium_term":"months","long_term":"lifetime"}[query["time_range"][0]]
                self.server.seen.add((NAMES[1], period))
            return self.reply({"items":[{"id":"a"*22,"name":TITLE,"artists":[{"name":"Audit Band"}]}],"next":None})
        handle = url.path.split("/")
        if len(handle) == 5 and handle[1:4] == ["api", "v1", "users"] and handle[4] in NAMES:
            name = handle[4]
            return self.reply({"item": {"id": name, "displayName": name}})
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
    local = f"http://127.0.0.1:{port}"
    replace(server/"StatsFmConnect.kt", "https://tuneprint.mliczek.com/verify-profile.html", local + "/verify-profile.html")
    replace(server/"StatsFmConnect.kt", "https://api.stats.fm/api/v1/users/", provider + "/api/v1/users/")
    replace(server/"StatsFmConnect.kt", "https://tuneprint.mliczek.com/api/login/", local + "/api/login/")
    for file in ("StatsFmConnect.kt","StatsFm.kt"):
        replace(server/file, "https://api.spotify.com/v1/me/top/tracks?", provider + "/spotify-top?")
    for key, auth, token, me in [
        ("google","https://accounts.google.com/o/oauth2/v2/auth","https://oauth2.googleapis.com/token","https://openidconnect.googleapis.com/v1/userinfo"),
        ("discord","https://discord.com/oauth2/authorize","https://discord.com/api/oauth2/token","https://discord.com/api/users/@me"),
        ("spotify","https://accounts.spotify.com/authorize","https://accounts.spotify.com/api/token",None)]:
        replace(server/"StatsFmConnect.kt", auth, provider + "/authorize")
        replace(server/"StatsFmConnect.kt", token, provider + "/token")
        if me: replace(server/"StatsFmConnect.kt", me, provider + "/me")
    replace(android/"StatsFmConnect.kt", "!url.isHttps", f'url.toString().substringBefore("#") != "{local}/verify-profile.html"')
    replace(folder/"server/src/main/resources/web/statsfm-connect.js", "url.protocol!=='https:'",
            f"url.origin+url.pathname!=='{local}/verify-profile.html'")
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
    print("PASS Android emulator + two Chrome sessions: social login and music import, three ranking periods per player, round results, podium and account stats")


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
            env=dict(os.environ,GOOGLE_CLIENT_ID="google",GOOGLE_CLIENT_SECRET="fixture",DISCORD_CLIENT_ID="discord",DISCORD_CLIENT_SECRET="fixture",SPOTIFY_CLIENT_ID="spotify",PORT=str(port),HOST="127.0.0.1",TUNEPRINT_ACCOUNTS_FILE=str(file)))
        stack.callback(lambda: (server.terminate(), server.wait(timeout=10)))
        for _ in range(100):
            try:
                with urllib.request.urlopen(base,timeout=1): break
            except OSError: time.sleep(.2)
        else: raise RuntimeError("Local backend did not start")
        device("reverse",f"tcp:{port}",f"tcp:{port}")
        stack.callback(device,"reverse","--remove",f"tcp:{port}")
        apk, = folder.glob("composeApp/build/outputs/apk/debug/*.apk")
        if b"package:" + PACKAGE.encode() in device("shell", "pm", "list", "packages", PACKAGE).splitlines():
            raise RuntimeError("The test package already exists on this emulator")
        device("install",str(apk))
        stack.callback(device,"uninstall",PACKAGE)
        stack.callback(device,"shell","rm","-f","/sdcard/tp-mixed.xml")
        device("shell","input","keyevent","KEYCODE_WAKEUP")
        device("shell","wm","dismiss-keyguard")
        device("shell","am","start","-W","-n",PACKAGE+"/pl.tuneprint.MainActivity")
        pw = stack.enter_context(sync_playwright())
        def verify(page, name):
            upstream.current = name
            page.locator("#discord" if name == NAMES[1] else "#google").click()
            if name == NAMES[1]:
                page.locator("#spotify").click()
            else:
                page.locator("#handle").fill(name)
                page.locator("#import").click()

        provider_port = f"tcp:{upstream.server_port}"
        device("reverse",provider_port,provider_port)
        stack.callback(device,"reverse","--remove",provider_port)
        android_text("Kontynuuj z Google lub Discordem", True)
        debug_port = device("forward", "tcp:0", "localabstract:chrome_devtools_remote").decode().strip()
        stack.callback(device, "forward", "--remove", "tcp:" + debug_port)
        mobile = pw.chromium.connect_over_cdp("http://127.0.0.1:" + debug_port)
        deadline = time.monotonic() + 30
        while True:
            tabs = mobile.contexts[0].pages
            mobile_page = next((p for p in tabs if p.url.startswith(base + "/verify-profile")), None)
            if mobile_page:
                break
            if time.monotonic() >= deadline:
                raise RuntimeError("Android Chrome did not open the verification form")
            if tabs:
                tabs[0].wait_for_timeout(200)
            else:
                time.sleep(.2)
        verify(mobile_page, NAMES[2])
        expect(mobile_page.locator("#done")).to_be_visible()
        path = mobile_page.locator("#done").get_attribute("href")
        assert path.startswith("/api/statsfm/connect/return#statsfm-claim=")
        link = "https://tuneprint.mliczek.com" + path
        result = device("shell","am","start","-W","-a","android.intent.action.VIEW","-d",link,"-p",PACKAGE)
        if b"Status: ok" not in result:
            raise RuntimeError("Android did not resolve the return link to the test package")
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
            with ctx.expect_page() as opened:
                page.locator("#verified-connect").click()
            verify(opened.value, NAMES[i])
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
        by_source = {profile["name"]: profile for profile in profiles}
        assert len(profiles) == 3 and set(by_source) == set(NAMES)
        for i, name in enumerate(NAMES):
            stats = by_source[name]["stats"]
            assert (stats["games"],stats["rounds"],stats["guessed"]) == (1,1,int(i<2)), stats
        assert not errors,errors


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="tp-mixed-",ignore_cleanup_errors=True) as tmp:
        with ThreadingHTTPServer(("127.0.0.1", 0), Rankings) as upstream:
            upstream.codes = {}
            upstream.seen = set()
            Thread(target=upstream.serve_forever, daemon=True).start()
            try:
                run(Path(tmp), upstream)
            finally:
                upstream.shutdown()
