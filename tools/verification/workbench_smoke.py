"""Dedicated emulator only. All generation, suggestions and visibility changes use loopback."""
import argparse
import json
import threading
from http.server import ThreadingHTTPServer

from android_smoke import Device
from editor_smoke import EditorFixture, document


class Workbench(EditorFixture):
    def do_GET(self):
        s = self.server
        if self.path == "/api/generation-runs?active=1":
            return self.reply(200, {"runs": [s.run] if s.run["state"] != "completed" else []})
        if self.path == "/api/generation-runs/demo":
            return self.reply(200, {"run": s.run})
        if self.path == "/api/stages/a/status":
            return self.reply(200, {"isPublic": s.public})
        super().do_GET()

    def do_POST(self):
        s = self.server
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        data = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        if self.path == "/api/generation-runs/demo/confirm-outline":
            s.confirmed = data
            s.run.update(state="completed", stageId="a")
            return self.reply(200, {"run": s.run})
        if self.path == "/api/chat/pi":
            assert data["config"]["piEnableWhiteboardTools"] is False
            assert [scene["id"] for scene in data["storeState"]["scenes"]] == ["s"]
            assert "Explain" in data["messages"][0]["parts"][0]["text"]
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            for text in ("存储容量", "与字节"):
                frame = {"type": "text_delta", "data": {"content": text}}
                self.wfile.write(f"data: {json.dumps(frame)}\n\n".encode())
            self.wfile.write(b'data: {"type":"done"}\n\n')
            return
        if self.path in ("/api/stages/a/publish", "/api/stages/a/unpublish"):
            if not s.allowed:
                return self.reply(401, {"error": "login_required"})
            s.public = self.path.endswith("/publish")
            return self.reply(200, {"success": True})
        self.reply(404, {})


def verify(d, s, mode):
    def tap(text):
        d.tap_scrolled(text, exact=True)

    def editor():
        tap("管理")
        tap("编辑课程")

    def field(text):
        d.tap_node(next(n for n in d.nodes() if n.get("class") == "android.widget.EditText"))
        d.replace(text)
        d.back()

    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    field(f"http://127.0.0.1:{s.server_port}")
    tap("连接")
    d.find("刷新", timeout=35)
    if mode == "outline":
        tap("等待确认大纲")
        d.find("确认并生成")
        field("Basics")
        tap("下移")
        d.screenshot("01-outline")
        tap("添加场景")
        field("Summary")
        tap("确认并生成")
        d.find("进入课堂", timeout=25)
        body = s.confirmed
        assert body["outlineRevision"] == 7 and body["commandId"].startswith("android-confirm-7-")
        rows = body["outlines"]
        assert [r["title"] for r in rows] == ["随堂练习", "Basics", "Summary"]
        assert [r["order"] for r in rows] == [1, 2, 3]
        assert len({r["id"] for r in rows}) == 3 and rows[1]["keyPoints"] == ["位", "字节"]
        print("PASS outline insert, ordering, content preservation, revision and command ID")
        return
    editor()
    d.find("课程工作台", timeout=35)
    if mode == "publish":
        tap("更多")
        tap("发布与分享")
        tap("确认公开发布")
        d.find("匿名访客不能发布")
        assert not s.public
        d.screenshot("06-login")
        s.allowed = True
        tap("刷新状态")
        tap("确认公开发布")
        d.find(f"http://127.0.0.1:{s.server_port}/classroom/a")
        assert s.public
        d.screenshot("07-public")
        tap("取消发布")
        d.find("当前未公开")
        assert not s.public and not s.writes
        print("PASS anonymous refusal, publish, link, unpublish and no course writes")
        return
    tap("AI 改页")
    field("Explain")
    tap("生成建议")
    d.find("存储容量与字节")
    d.screenshot("02-suggestion")
    tap("应用建议")
    tap("下一页")
    tap("撤销")
    d.find("Memory")
    tap("重做")
    d.find("存储容量与字节")
    assert not s.writes
    d.screenshot("03-redo")
    tap("返回")
    tap("保留草稿并退出")
    d.find("我的课程")
    d.start(restart=True)
    d.find("刷新", timeout=35)
    editor()
    d.find("恢复本机草稿")
    d.screenshot("04-resume")
    tap("恢复")
    d.find("存储容量与字节")
    tap("保存")
    d.find("我的课程")
    assert s.writes == 1
    assert "存储容量与字节" in s.document["scenes"][0]["content"]["canvas"]["elements"][0]["content"]
    editor()
    tap("更多")
    tap("恢复上一版")
    d.screenshot("05-history")
    tap("恢复")
    d.find("Memory")
    assert s.writes == 1
    print("PASS streamed suggestion, cross-page undo, redo, local draft restart, save and history")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("mode", choices=["outline", "ai", "publish"])
    args = parser.parse_args()
    device = Device(args)
    with ThreadingHTTPServer(("127.0.0.1", 0), Workbench) as server:
        server.document = document()
        server.cards = [{"id": "a", "name": "计算机基础", "sceneCount": 2}]
        server.folders = []
        server.failure = server.writes = 0
        server.unavailable = server.allowed = server.public = False
        server.run = {"id": "demo", "state": "awaiting_outline_confirmation" if args.mode == "outline" else "completed",
                      "input": {"requirement": "计算机基础"}, "outline": {"revision": 7, "outlines": [
                          {"id": "one", "title": "存储", "description": "计算机存储单位", "type": "slide",
                           "keyPoints": ["位", "字节"], "order": 1},
                          {"id": "two", "title": "随堂练习", "type": "quiz", "order": 2}]}}
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        device.adb("reverse", port, port)
        try:
            verify(device, server, args.mode)
        finally:
            device.adb("reverse", "--remove", port)
            server.shutdown()
