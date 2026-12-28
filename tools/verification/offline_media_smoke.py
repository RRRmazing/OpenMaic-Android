"""Run on a dedicated emulator with a small local MP4. No external media requests."""
import argparse
import io
import json
import threading
import time
import wave
import zipfile
from http.server import ThreadingHTTPServer
from pathlib import Path

from android_smoke import Device, PACKAGE
from editor_smoke import EditorFixture, document
from local_copy_smoke import copies, remove, save


class MediaFixture(EditorFixture):
    def do_GET(self):
        if self.path in self.server.media:
            data = self.server.media[self.path]
            self.send_response(200)
            self.send_header("Content-Type", "video/mp4" if self.path.endswith("mp4") else "audio/wav")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        else:
            super().do_GET()


def configure(server, video):
    server.document = document()
    server.document["stage"]["name"] = "MediaCheck"
    server.cards = [dict(id="a", name="MediaCheck", sceneCount=2)]
    server.folders = []
    server.failure = 0
    audio = io.BytesIO()
    with wave.open(audio, "wb") as wav:
        wav.setparams((1, 2, 8000, 0, "NONE", "NONE"))
        wav.writeframes(bytes(32000))
    prefix = "/api/classroom-media/"
    server.media = {prefix + "test.mp4": video, prefix + "test.wav": audio.getvalue()}
    canvas = server.document["scenes"][0]["content"]["canvas"]
    canvas["elements"] = [
        dict(id="v", type="video", left=10, top=0, width=980, height=375, src=prefix + "test.mp4"),
        dict(id="a1", type="audio", left=10, top=380, width=980, height=170, mediaRef=prefix + "test.wav"),
    ]
    server.document["scenes"][1] = dict(server.document["scenes"][0], id="second", order=2, title="Review")


def download(d, server):
    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    address = f"http://127.0.0.1:{server.server_port}"
    def field():
        return next(n for n in d.nodes() if n.get("class") == "android.widget.EditText")

    for _ in range(3):
        d.tap_node(field())
        time.sleep(1)
        d.replace(address)
        if field().get("text") == address:
            break
    else:
        raise AssertionError("Service address was not replaced")
    d.back()
    d.tap("连接", exact=True)
    d.find("刷新", exact=True, timeout=35)
    d.tap_scrolled("MediaCheck")
    d.find("导出", exact=True)
    before = copies(d)
    save(d)
    identity, = copies(d) - before
    name = f"files/imported/{identity}-MediaCheck.zip"
    raw = d.adb("exec-out", "run-as", PACKAGE, "cat", name)
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        manifest = json.loads(archive.read("manifest.json"))
        assert len(manifest["mediaIndex"]) == 2
        assert "/api/classroom-media/" not in json.dumps(manifest)
        for scene in manifest["scenes"]:
            items = scene["content"]["canvas"]["elements"]
            for item, original in zip(items, server.media.values(), strict=True):
                path = item["src"]
                assert path in manifest["mediaIndex"] and archive.read(path) == original
    print("PASS two scenes, two unique media entries, byte-identical MP4 and WAV", flush=True)
    return identity


def reopen(d, identity):
    d.start(restart=True)
    d.find("设置", exact=True, timeout=50)
    d.tap_scrolled(identity[:8])
    d.find("导出", exact=True)
    time.sleep(3)
    d.screenshot("01-offline")
    d.tap("‹ 课程", exact=True)
    remove(d, identity)
    assert identity not in copies(d)
    print("PASS offline reopen after fixture shutdown and cleanup of this copy", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--video", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    args = parser.parse_args()
    device = Device(args)
    with ThreadingHTTPServer(("127.0.0.1", 0), MediaFixture) as service:
        configure(service, Path(args.video).read_bytes())
        threading.Thread(target=service.serve_forever, daemon=True).start()
        port = f"tcp:{service.server_port}"
        device.adb("reverse", port, port)
        try:
            copy_id = download(device, service)
        finally:
            device.adb("reverse", "--remove", port)
            service.shutdown()
    reopen(device, copy_id)
