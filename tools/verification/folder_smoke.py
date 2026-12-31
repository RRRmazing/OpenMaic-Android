"""Exercise library controls against an isolated loopback fixture on a dedicated emulator."""
import argparse
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from android_smoke import Device


class Library(BaseHTTPRequestHandler):
    def reply(self, code, data):
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        if self.path == "/api/stages":
            self.send_header("Set-Cookie", "anonymous_id=library-test; Path=/; Max-Age=3600")
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def handle_api(self):
        state = self.server
        method, path = self.command, self.path
        if path.startswith("/api/folders"):
            if "anonymous_id=library-test" not in self.headers.get("Cookie", ""):
                return self.reply(401, {})
            if state.failure:
                if state.failure == 403:
                    state.denied.set()
                message = "访问被拒绝 (403)" if state.failure == 403 else "文件夹服务暂不可用"
                return self.reply(state.failure, {"error": {"message": message}})
        if method == "GET":
            routes = {
                "/api/access-code/status": {"enabled": False},
                "/api/health": {"status": "ok"},
                "/api/generation-runs?active=1": {"runs": []},
                "/api/stages": {"stages": state.cards},
                "/api/folders": {"folders": state.folders},
            }
            return self.reply(200 if path in routes else 404, routes.get(path, {}))
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        if (method, path) == ("POST", "/api/folders") and not state.folders:
            state.folders.append({"id": "f1", "name": body["name"]})
            return self.reply(200, {"folder": state.folders[0]})
        if (method, path) == ("PATCH", "/api/folders/f1"):
            state.folders[0]["name"] = body["name"]
            return self.reply(200, {"folder": state.folders[0]})
        if (method, path) == ("POST", "/api/folders/members") and body["stageId"] == "a":
            assert body["folderId"] in ("f1", None)
            state.cards[0]["folderId"] = body["folderId"]
        elif (method, path) == ("DELETE", "/api/folders/f1?mode=ungroup"):
            state.folders.clear()
            state.cards[0].pop("folderId", None)
        else:
            return self.reply(400, {})
        self.reply(200, {"ok": True})

    do_GET = do_POST = do_DELETE = do_PATCH = handle_api


def verify(d, state):
    def tap(label):
        d.tap_scrolled(label, exact=True)

    def field(index, text):
        d.tap_node([n for n in d.nodes() if n.get("class") == "android.widget.EditText"][index])
        d.replace(text)
        d.back()

    def wait_for_move():
        for _ in range(40):
            if state.cards[0].get("folderId") == "f1":
                return
            time.sleep(.25)
        raise AssertionError("Course membership did not change")

    d.start(restart=True)
    tap("设置")
    field(0, f"http://127.0.0.1:{state.server_port}")
    tap("连接")
    d.find_scrolled("文件夹", exact=True)
    tap("文件夹")
    tap("新建文件夹")
    field(0, "Math")
    state.failure = 503
    tap("保存")
    d.find("文件夹服务暂不可用")
    state.failure = 0
    tap("保存")
    d.find_scrolled("Math", exact=True)
    tap("管理")
    tap("移动到文件夹")
    tap("Math")
    wait_for_move()
    d.start(restart=True)
    tap("Math")
    d.find_scrolled("线性代数")
    assert not any(n.get("text") == "数据结构" for n in d.nodes())
    d.screenshot("01-folder")
    tap("文件夹")
    tap("重命名文件夹")
    field(0, "Algebra")
    tap("保存")
    d.find_scrolled("Algebra")
    tap("全部")
    tap("搜索课程名称或简介")
    d.enter("matrix")
    d.back()
    d.find_scrolled("线性代数")
    assert not any(n.get("text") == "数据结构" for n in d.nodes())
    d.screenshot("02-search")
    tap("清除")
    tap("Algebra")
    tap("管理")
    tap("移动到文件夹")
    tap("未分类")
    d.find_scrolled("这里还没有课程")
    assert state.cards[0]["folderId"] is None
    tap("未分类")
    tap("管理")
    tap("移动到文件夹")
    tap("Algebra")
    wait_for_move()
    tap("Algebra")
    tap("文件夹")
    tap("删除文件夹")
    d.screenshot("03-ungroup")
    tap("删除")
    tap("未分类")
    d.find_scrolled("线性代数")
    d.find_scrolled("数据结构")
    assert not state.folders and len(state.cards) == 2
    state.failure = 404
    d.start(restart=True)
    d.find_scrolled("线性代数")
    assert not any(n.get("text") == "文件夹" for n in d.nodes())
    state.failure = 403
    d.start(restart=True)
    assert state.denied.wait(30), "The permission check did not run"
    d.find("刷新", exact=True, timeout=30)
    time.sleep(1)
    d.scroll()
    assert not any(n.get("text") in ("线性代数", "数据结构", "搜索课程名称或简介", "文件夹") for n in d.nodes())
    print("PASS folder writes, session, retry, restart, search, ungroup, fallback and access denial")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    device = Device(parser.parse_args())
    with ThreadingHTTPServer(("127.0.0.1", 0), Library) as server:
        server.cards = [
            {"id": "a", "name": "线性代数", "description": "Matrix operations", "sceneCount": 7},
            {"id": "b", "name": "数据结构", "sceneCount": 5},
        ]
        server.folders = []
        server.failure = 0
        server.denied = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        device.adb("reverse", port, port)
        try:
            verify(device, server)
        finally:
            device.adb("reverse", "--remove", port)
            server.shutdown()
