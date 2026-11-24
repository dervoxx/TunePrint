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
    def do_GET(self):
        url = urlsplit(self.path)
        query = parse_qs(url.query)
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
    for filename, endpoint in [("PlayerAccount.kt", "/api/account/$path"),
                               ("PlayerAccount.kt", '/api/account"'), ("StatsFmTopTracks.kt", "/api/statsfm/tracks")]:
        replace(android/filename, "https://tuneprint.mliczek.com"+endpoint, f"http://127.0.0.1:{port}"+endpoint)
    replace(folder/"server/src/main/kotlin/pl/tuneprint/server/StatsFm.kt",
            "https://api.stats.fm/api/", f"http://127.0.0.1:{upstream}/api/")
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
    play(folder,port)
    assert upstream.seen == {(name, period) for name in NAMES for period in ("weeks","months","lifetime")}, upstream.seen
    print("PASS Android emulator + two Chrome sessions: registration, three ranking periods per player, round results, podium and account stats")


def play(folder,port):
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

    passwords = [secrets.token_hex(12) for _ in NAMES]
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
        device("install","-r",str(apk))
        stack.callback(device,"uninstall",PACKAGE)
        stack.callback(device,"shell","rm","-f","/sdcard/tp-mixed.xml")
        device("shell","input","keyevent","KEYCODE_WAKEUP")
        device("shell","wm","dismiss-keyguard")
        device("shell","am","start","-W","-n",PACKAGE+"/pl.tuneprint.MainActivity")
        android_text("Załóż konto TunePrint", True)

        def fill_android(label, value):
            android_text(label, True)
            device("shell","input","text",value)
            device("shell","input","keyevent","KEYCODE_BACK")

        fill_android("Nazwa konta", NAMES[2])
        fill_android("Hasło TunePrint", passwords[2])
        android_text("Utwórz konto", True)
        fill_android("Publiczny profil stats.fm", NAMES[2])
        android_text("Pobierz utwory", True)
        pw = stack.enter_context(sync_playwright())
        browser = pw.chromium.launch(executable_path=str(Path(os.environ["PROGRAMFILES"])/"Google/Chrome/Application/chrome.exe"))
        stack.callback(browser.close)
        pages = []
        errors = []
        for i in range(2):
            ctx = browser.new_context()
            ctx.route("**/*",lambda r:r.continue_() if r.request.url.startswith(base+"/") else r.abort())
            ctx.route("https://fixture.mzstatic.com/**",lambda r:r.fulfill(
                path=folder/"composeApp/src/androidMain/assets/audit.wav",content_type="audio/wav",
                headers={"Access-Control-Allow-Origin":"*"}))
            page = ctx.new_page()
            page.on("pageerror",lambda e:errors.append(str(e)))
            page.goto(base)
            page.locator("#auth-mode").click()
            page.locator("#account-form [name=name]").fill(NAMES[i])
            page.locator("#account-form [name=password]").fill(passwords[i])
            page.locator("#account-form button[type=submit]").click()
            page.locator("#source-form [name=source]").fill("https://stats.fm/"+NAMES[i])
            page.locator("#source-form button[type=submit]").click()
            expect(page.locator("#nick")).to_have_value(NAMES[i])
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
        for i, name in enumerate(NAMES):
            login = urllib.request.Request(base+"/api/account/signin",
                data=json.dumps(dict(name=name,password=passwords[i])).encode(),
                headers={"Content-Type":"application/json"})
            with urllib.request.urlopen(login,timeout=10) as response:
                k = json.load(response)["token"]
            req = urllib.request.Request(base+"/api/account",headers={"Authorization":"Bearer "+k})
            stats = json.load(urllib.request.urlopen(req))["stats"]
            assert (stats["games"],stats["rounds"],stats["guessed"]) == (1,1,int(i<2)), stats
        assert not errors,errors


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="tp-mixed-",ignore_cleanup_errors=True) as tmp:
        with ThreadingHTTPServer(("127.0.0.1", 0), Rankings) as upstream:
            upstream.seen = set()
            Thread(target=upstream.serve_forever, daemon=True).start()
            try:
                run(Path(tmp), upstream)
            finally:
                upstream.shutdown()
