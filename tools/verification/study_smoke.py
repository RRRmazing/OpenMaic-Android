"""Study sync regression on a dedicated emulator. Local course fixture, real loopback runtime."""
import argparse
import json
import threading
import time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

from android_smoke import Device
from editor_smoke import document
from server_smoke import Api


class Classroom(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # Runtime URLs identify a learner.

    def reply(self, data, status=200):
        self.send_response(status)
        if self.path == "/api/stages":
            self.send_header("Set-Cookie", f"anonymous_id={self.server.visitor}; Path=/; Max-Age=3600")
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def handle_request(self):
        s = self.server
        path = self.path
        if path.startswith("/api/persistence/"):
            if "anonymous_id=alpha" not in self.headers.get("Cookie", "") or s.visitor != "alpha":
                return self.reply({}, 403)
            body = None
            if self.command == "POST":
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if path.endswith("/records"):
                    assert "expectedLastSeq" in body
                    s.writes += 1
            try:
                result = s.api.call(path, self.command, body)
            except RuntimeError as exc:
                return self.reply({}, 409 if ": 409 " in str(exc) else 500)
            if self.command == "POST" and path.endswith("/records"):
                s.record = result
            return self.reply(result)
        routes = {
            "/api/access-code/status": {"enabled": False},
            "/api/health": {"status": "ok"},
            "/api/stages": {"stages": [{"id": s.stage, "name": "计算机基础", "sceneCount": 2}]},
            "/api/stages/" + s.stage: s.course,
            "/api/folders": {"folders": []},
            "/api/agents": {"agents": []},
            "/api/generation-runs?active=1": {"runs": []},
        }
        self.reply(routes.get(path, {}), 200 if path in routes else 404)

    do_GET = do_POST = handle_request


def verify(d, s):
    def open_notes():
        d.tap_scrolled("计算机基础")
        d.tap("笔记", exact=True, timeout=35)
        d.find("课堂笔记")

    def field():
        return next(n for n in d.nodes() if n.get("class") == "android.widget.EditText")

    def edit(value):
        d.tap_node(field())
        d.replace(value)
        d.back()

    d.start(restart=True)
    d.tap("设置", exact=True, timeout=50)
    edit(f"http://127.0.0.1:{s.server_port}")
    d.tap_scrolled("连接", exact=True)
    d.find("刷新", timeout=35)
    open_notes()
    edit("Study note A")
    d.tap("同步笔记与进度")
    d.find("服务端暂无记录", timeout=35)
    d.screenshot("01-upload")
    d.tap("上传本机记录")
    for _ in range(40):
        if s.record:
            break
        time.sleep(.5)
    assert s.writes == 1 and s.record and s.record["payload"]["notes"] == "Study note A"
    print("PASS runtime upload and one-shot write", flush=True)
    edit("Local draft")
    d.tap("同步笔记与进度")
    d.find("恢复到本机")
    d.find("Study note A", exact=True)
    d.screenshot("02-preview")
    d.tap("恢复到本机")
    d.tap("笔记", exact=True)
    d.find("Study note A", exact=True)
    d.screenshot("03-restored")
    print("PASS restore by scene ID", flush=True)
    edit("Unsaved local")
    d.tap("同步笔记与进度")
    d.find("恢复到本机")
    import uuid
    previous = s.record
    url = "/api/persistence/runtime/sessions/" + previous["sessionId"] + "/records"
    other = dict(previous, id=str(uuid.uuid4()), expectedLastSeq=previous["seq"],
                 payload=dict(version=1, notes="Other device"))
    del other["seq"]
    s.api.call(url, "POST", other)
    d.tap("上传本机记录")
    time.sleep(4)
    assert s.writes == 2 and s.api.call(url)[-1]["payload"]["notes"] == "Other device"
    assert field().get("text") == "Unsaved local"
    d.tap("同步笔记与进度")
    d.find("Other device", exact=True)
    d.screenshot("04-conflict")
    d.tap("取消", exact=True)
    print("PASS stale append refused without retry, both versions retained", flush=True)
    for visitor, expected in [("beta", ""), ("alpha", "Unsaved local")]:
        s.visitor = visitor
        d.start(restart=True)
        d.find("刷新", timeout=45)
        time.sleep(2)
        open_notes()
        assert field().get("text", "") == expected
        d.screenshot("05-" + visitor)
    print("PASS same server and course, two visitor notes isolated across restart", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    args = parser.parse_args()
    device = Device(args)
    with ThreadingHTTPServer(("127.0.0.1", 0), Classroom) as server:
        server.api = Api("http://127.0.0.1:3300")
        server.api.call("/api/access-code/verify", "POST", dict(code="openmaic-local-verification-2026"))
        server.stage = server.api.call("/api/stages", "POST", dict(name="Android sync test"))["stage"]["id"]
        server.visitor, server.writes, server.record = "alpha", 0, None
        server.course = document()
        server.course["stage"]["id"] = server.stage
        for scene in server.course["scenes"]:
            scene["stageId"] = server.stage
        port = f"tcp:{server.server_port}"
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            device.adb("reverse", port, port)
            verify(device, server)
        finally:
            server.shutdown()
            server.api.call("/api/stages/" + server.stage, "DELETE")
            device.adb("reverse", "--remove", port)
