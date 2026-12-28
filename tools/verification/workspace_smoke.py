"""Exercise the Android workspace with an isolated loopback Agent Runtime fixture."""
import argparse
import json
import threading
from http.server import ThreadingHTTPServer

from android_smoke import Device
from editor_smoke import EditorFixture, document


class WorkspaceFixture(EditorFixture):
    def do_GET(self):
        if not self.path.startswith("/api/agent/"):
            return super().do_GET()
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        if self.path == "/api/agent/skills":
            return self.reply(200, [dict(id="explain", title="解释概念", description="按例子说明")])
        if self.path == "/api/agent/sessions":
            return self.reply(200, self.server.sessions)
        assert self.path == "/api/agent/sessions/session-123/events"
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        for name, data in [
            ("user_message", dict(text="Explain memory")),
            ("message_end", dict(message=dict(role="assistant", content=[
                dict(type="thinking", text="Internal only"), dict(type="text", text="Stored reply")]))),
            ("caught_up", {}),
        ]:
            frame = dict(data=data) if name != "caught_up" else {}
            self.wfile.write(f"event: {name}\ndata: {json.dumps(frame)}\n\n".encode())

    def do_POST(self):
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/api/agent/sessions":
            assert body["stageId"] == "a" and body["existingCourse"] and body["skill"] == "explain"
            entry = dict(id="session-123", stageId="a", title="复习存储单位", status="succeeded")
            self.server.sessions.append(entry)
            return self.reply(202, entry)
        assert self.path == "/api/agent/sessions/session-123/messages"
        assert body == {"text": "Explain memory"}
        self.server.sent += 1
        self.reply(202, dict(id="session-123", message=dict(seq=1)))


def verify(d, s):
    def open_dialog():
        d.tap_scrolled("管理", exact=True)
        d.tap("工作台会话", exact=True)
        d.find("刷新列表")

    def field():
        return next(n for n in d.nodes() if n.get("class") == "android.widget.EditText")

    d.start(restart=True)
    d.tap("设置", exact=True, timeout=50)
    d.tap_node(field())
    d.replace(f"http://127.0.0.1:{s.server_port}")
    d.back()
    d.tap("连接", exact=True)
    d.find("刷新", timeout=35)
    open_dialog()
    d.tap("选择技能")
    d.find("解释概念")
    d.screenshot("01-skills")
    d.tap("解释概念")
    d.tap("新建会话")
    d.find("已建立会话")
    d.tap_node(field())
    d.enter("Explain memory")
    d.back()
    d.tap("发送指令")
    d.find("确认发送指令")
    d.screenshot("02-confirm")
    d.tap("取消", exact=True)
    assert s.sent == 0
    d.tap("发送指令")
    d.tap("确认发送", exact=True)
    d.find("服务端已接收")
    assert s.sent == 1 and len(s.sessions) == 2
    print("PASS skill selection, create, cancel and one confirmed send", flush=True)
    d.start(restart=True)
    d.find("刷新", timeout=40)
    open_dialog()
    d.find("复习存储单位")
    assert not any("Wrong course" in n.get("text", "") for n in d.nodes())
    d.screenshot("03-sessions")
    d.tap("复习存储单位")
    d.find("Stored reply")
    d.find("Explain memory")
    assert not any("Internal only" in n.get("text", "") for n in d.nodes())
    d.screenshot("04-restored")
    print("PASS course filtering, reopen after restart and visible text replay", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    device = Device(parser.parse_args())
    with ThreadingHTTPServer(("127.0.0.1", 0), WorkspaceFixture) as server:
        server.document = document()
        server.cards = [dict(id="a", name="计算机基础", sceneCount=2)]
        server.folders = []
        server.failure = server.sent = 0
        server.sessions = [dict(stageId="b", id="other", title="Wrong course")]
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        device.adb("reverse", port, port)
        try:
            verify(device, server)
        finally:
            device.adb("reverse", "--remove", port)
            server.shutdown()
