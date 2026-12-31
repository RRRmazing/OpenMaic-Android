"""Only for a dedicated emulator. Owner-scoped loopback fixture, no real backend writes."""
import argparse
import io
import json
import threading
from http.server import ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlsplit

from android_smoke import Device
from editor_smoke import document
from workbench_smoke import Workbench


ORIGINAL = ("1 byte = 8 bits.\n1 KiB = 1024 bytes.\n1 MiB = 1024 KiB.\n" * 55 + "PRIVATE_TAIL").encode()


class Materials(Workbench):
    def handle_materials(self):
        s = self.server
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        url = urlsplit(self.path)
        path = url.path.removeprefix("/api/materials")
        query = parse_qs(url.query)
        if path == "" and self.command == "POST":
            assert not query
            assert self.rfile.read(int(self.headers["Content-Length"])) == ORIGINAL
            filename = unquote(self.headers["x-material-filename"])
            assert filename == s.files["m"]["originalName"], filename
            uploaded = dict(s.files["m"], materialId="upload", name="上传副本.txt")
            s.files = {"upload": uploaded, **s.files}
            return self.reply(201, s.files["upload"])
        data = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        if path == "/library":
            if s.denied:
                return self.reply(403, {"error": "denied"})
            assert query["sources"] == ["1"]
            result = list(s.files.values())
            if "folderId" in query:
                result = [f for f in result if f["folderId"] == query["folderId"][0]]
            if "query" in query:
                s.search = query["query"][0]
                result = [f for f in result if s.search in f["name"]]
            if "before" in query:
                assert query["before"] == ["next+/="]
                result = result[2:]
                s.paged = True
            total = sum(f["bytes"] for f in s.files.values())
            page = {"materials": result[:2], "limits": {"usedCount": len(s.files), "maxCount": 50, "usedBytes": total}}
            if len(result) > 2:
                page["nextBefore"] = "next+/="
            return self.reply(200, page)
        if path == "/folders" and self.command == "GET":
            return self.reply(200, {"folders": s.groups})
        if path == "/folders" and self.command == "POST":
            s.groups.append({"id": "g", "name": data["name"], "materialCount": 0})
            return self.reply(201, {"folder": s.groups[0], "created": True})
        if path == "/folders/g" and self.command == "PATCH":
            s.groups[0]["name"] = data["name"]
            return self.reply(200, {"folder": s.groups[0]})
        if path == "/folders/g" and self.command == "DELETE":
            s.groups.clear()
            for f in s.files.values():
                f.update(folderId=None, folderName=None)
        elif path == "/move":
            assert data == {"materialIds": ["m"], "folderId": "g"}
            s.files["m"].update(folderId="g", folderName=s.groups[0]["name"])
            s.groups[0]["materialCount"] = 1
            return self.reply(200, {"status": "moved"})
        elif path == "/m/original":
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.end_headers()
            self.wfile.write(ORIGINAL)
            return
        elif path == "/b/extraction":
            s.files["b"]["extraction"] = {"status": "pending"}
            return self.reply(200, {"status": "pending"})
        else:
            key = path[1:]
            file = s.files[key]
            if self.command == "GET":
                detail = dict(file)
                if key == "m":
                    detail["extraction"] = {"status": "ready", "textChars": len(ORIGINAL), "pageCount": 1}
                return self.reply(200, {"material": detail})
            if self.command == "PATCH":
                file.update(name=data["name"])
                return self.reply(200, {"status": "renamed"})
            assert self.command == "DELETE"
            del s.files[key]
        self.send_response(204)
        self.end_headers()

    def do_GET(self):
        if self.path.startswith("/api/materials"):
            return self.handle_materials()
        super().do_GET()

    do_PATCH = do_DELETE = handle_materials

    def do_POST(self):
        if self.path.startswith("/api/materials"):
            return self.handle_materials()
        if self.path == "/api/generation-runs":
            data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            assert data["materialIds"] == ["m"]
            self.server.generated.append(data["requirement"])
            return self.reply(200, {"run": self.server.run})
        if self.path == "/api/chat/pi":
            body = self.rfile.read(int(self.headers["Content-Length"]))
            prompt = json.loads(body)["messages"][0]["parts"][0]["text"]
            assert "@存储.txt\n1 byte = 8 bits." in prompt and "已截取" in prompt and "PRIVATE_TAIL" not in prompt
            self.server.referenced = True
            self.rfile = io.BytesIO(body)
        super().do_POST()


def verify(d, s, mode):
    def tap(text):
        d.tap_scrolled(text, exact=True)

    def field(value):
        d.tap_node(next(n for n in d.nodes() if n.get("class") == "android.widget.EditText"))
        d.replace(value)
        d.back()

    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    field(f"http://127.0.0.1:{s.server_port}")
    tap("连接")
    d.find("刷新", timeout=35)
    if mode == "ai":
        tap("管理")
        tap("编辑课程")
        d.find("课程工作台", timeout=35)
        tap("AI 改页")
        field("Explain")
        tap("@ 引用资料")
        tap("存储.txt")
        tap("引用文本片段")
        d.find("移除引用")
        assert not s.referenced
        d.screenshot("05-reference")
        tap("生成建议")
        d.find("存储容量与字节")
        assert s.referenced and not s.writes
        print("PASS preview, explicit send, bounded excerpt, streamed suggestion, no course writes")
        return
    tap("知识库")
    d.find("存储.txt")
    if mode == "transfer":
        tap("存储.txt")
        tap("保存原件")
        d.tap("SAVE", exact=True, timeout=30)
        d.find("原件已保存", timeout=30)
        tap("返回")
        tap("上传资料")
        # DocumentsUI's preview icon also includes the name in its description.
        filename = s.files["m"]["originalName"]
        d.find(filename, timeout=30)
        d.tap_node(next(n for n in d.nodes() if n.get("text") == filename
                        and n.get("resource-id") == "android:id/title"))
        d.find("上传副本.txt", timeout=30)
        assert "upload" in s.files
        print("PASS DocumentsUI original save and classic upload, matching bytes and UTF-8 filename")
        return
    if mode == "reuse":
        tap("存储.txt")
        d.find("添加到课程生成")
        d.screenshot("03-detail")
        tap("添加到课程生成")
        d.find("存储.txt ×")
        tap("知识库")
        tap("存储.txt")
        tap("添加到课程生成")
        d.find("本次生成已添加")
        tap("返回")
        tap("关闭")
        field("Memory")
        d.screenshot("04-generation")
        tap("生成课堂  ↗")
        d.find("进入课堂")
        tap("返回")
        tap("知识库")
        tap("存储.txt")
        tap("添加到课程生成")
        field("Bytes")
        tap("生成课堂  ↗")
        d.find("进入课堂")
        assert s.generated == ["Memory", "Bytes"]
        print("PASS classic attachment, duplicate blocked, same materialIds for two topics")
        return
    d.screenshot("01-library")
    tap("加载更多")
    tap("图示.pdf")
    d.find("仅供智能体")
    assert s.paged
    tap("返回")
    tap("新建文件夹")
    field("Notes")
    tap("确认")
    tap("存储.txt")
    tap("移动到")
    tap("Notes")
    tap("全部资料 ▾")
    tap("Notes (1)")
    d.find("存储.txt")
    d.screenshot("02-folder")
    tap("修改文件夹名称")
    field("Data")
    tap("确认")
    d.find("Data ▾")
    tap("删除文件夹")
    tap("确认")
    tap("存储.txt")
    tap("重命名资料")
    field("Unit")
    tap("确认")
    d.find("Unit")
    assert not s.groups and s.files["m"]["folderId"] is None
    tap("练习.md")
    tap("请求提取")
    tap("确认")
    d.find("排队中")
    field("Uni")
    tap("搜索")
    tap("Unit")
    tap("删除资料")
    tap("确认")
    d.find("没有符合条件")
    assert s.search == "Uni" and "m" not in s.files
    print("PASS pagination, agent-only restriction, folder CRUD, move, rename, retry, search and delete")
    s.denied = True
    tap("刷新")
    d.find("设置")
    assert not any(n.get("text") == "计算机基础" for n in d.nodes())
    print("PASS 403 hides private data")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("mode", choices=["manage", "reuse", "ai", "transfer"])
    args = parser.parse_args()
    device = Device(args)
    device.output.mkdir(exist_ok=True, parents=True)
    with ThreadingHTTPServer(("127.0.0.1", 0), Materials) as server:
        server.document = document()
        server.cards = [{"id": "a", "name": "计算机基础", "sceneCount": 2}]
        server.folders = []
        server.failure = server.writes = 0
        server.unavailable = server.denied = server.referenced = server.paged = False
        server.groups = []
        server.generated = []
        server.files = {k: {"materialId": k, "kind": "source", "name": n, "mime": mime, "bytes": size,
                            "folderId": None, "extraction": {"status": status}}
                        for k, n, mime, size, status in [
                            ("m", "存储.txt", "text/plain", len(ORIGINAL), "done"),
                            ("b", "练习.md", "text/markdown", 921, "failed"),
                            ("p", "图示.pdf", "application/pdf", 1024, "done")]}
        if args.mode == "transfer":
            server.files["m"]["originalName"] = f"存储-{server.server_port}.txt"
        server.run = {"id": "demo", "state": "completed", "stageId": "a", "input": {"requirement": "Memory"}}
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        device.adb("reverse", port, port)
        try:
            verify(device, server, args.mode)
        finally:
            device.adb("reverse", "--remove", port)
            server.shutdown()
