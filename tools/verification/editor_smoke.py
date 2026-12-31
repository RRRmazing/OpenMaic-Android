"""Run editor checks on a dedicated emulator. The fixture never touches a user's server."""
import argparse
import copy
import json
import threading
import time
from http.server import ThreadingHTTPServer

from android_smoke import Device
from folder_smoke import Library


def document():
    return {
        "dslVersion": 1, "stage": {"id": "a", "name": "计算机基础", "updatedAt": 1},
        "outline": {"generationComplete": True, "extra": "preserve"},
        "scenes": [
            {"id": "s", "stageId": "a", "order": 1, "title": "存储单位", "type": "slide",
             "actions": [], "content": {"type": "slide", "canvas": {
                 "viewportSize": 1000, "viewportRatio": .5625, "elements": [
                     {"id": "t", "type": "text", "left": 80, "top": 90, "width": 840, "height": 170,
                      "content": '<p style="font-size:52px;color:#42318a">Memory</p>'}]}}},
            {"id": "q", "stageId": "a", "order": 2, "title": "随堂练习", "type": "quiz",
             "actions": [], "content": {"type": "quiz", "questions": [
                 {"id": "one", "type": "single", "question": "1 字节包含多少位？", "points": 5,
                  "options": [{"value": "A", "label": "8 bits"}, {"value": "B", "label": "16 bits"}],
                  "answer": ["A"], "analysis": "按字节换算。", "hasAnswer": True}]}},
        ],
    }


class EditorFixture(Library):
    def do_GET(self):
        if self.path == "/api/stages/a":
            return self.reply(200, self.server.document)
        if self.path == "/api/agents":
            return self.reply(200, {"agents": []})
        super().do_GET()

    def do_PUT(self):
        state = self.server
        state.writes += 1
        assert self.path == "/api/stages/a"
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if state.unavailable:
            return self.reply(503, {"error": {"message": "保存服务暂不可用"}})
        state.document = data
        data["stage"]["updatedAt"] += 1
        self.reply(200, {"success": True})


def verify(d, state, extended):
    def tap(label):
        d.tap_scrolled(label, exact=True)

    def edit(old, value):
        d.tap_scrolled(old, exact=True)
        d.replace(value)
        d.back()

    def open_editor():
        tap("管理")
        tap("编辑课程")
        d.find("课程工作台", timeout=35)

    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    d.tap_node(next(n for n in d.nodes() if n.get("class") == "android.widget.EditText"))
    d.replace(f"http://127.0.0.1:{state.server_port}")
    d.back()
    tap("连接")
    d.find("刷新", timeout=30)
    if extended:
        quiz = state.document["scenes"][1]
        multi = quiz["content"]["questions"][0]
        multi.update(type="multiple", question="选择常见的数据宽度")
        short = copy.deepcopy(quiz)
        short.update(id="short", order=3, title="简答练习")
        short["content"]["questions"] = [
            {"id": "two", "type": "short_answer", "question": "字节的英文名称是什么？", "points": 2,
             "answer": ["Bits"], "commentPrompt": "Initial"}]
        state.document["scenes"].append(short)
        open_editor()
        tap("下一页")
        d.tap_node([n for n in d.nodes() if n.get("class") == "android.widget.CheckBox"][1])
        edit("5", "0")
        tap("保存")
        d.find("分值应为正整数")
        d.screenshot("06-validation")
        assert state.writes == 0
        edit("0", "8")
        assert not any("分值应为正整数" in n.get("text", "") for n in d.nodes())
        d.screenshot("07-multiple")
        tap("下一页")
        edit("Bits", "Byte")
        edit("Initial", "Accept byte")
        d.screenshot("05-short")
        tap("保存")
        d.find("我的课程", timeout=30)
        assert state.writes == 1
        first, second = [s["content"]["questions"][0] for s in state.document["scenes"][1:]]
        assert first["answer"] == ["A", "B"] and first["points"] == 8
        assert second["answer"] == ["Byte"] and second["commentPrompt"] == "Accept byte"
        print("PASS validation, multiple answers, points, short answer and grading guidance")
        return
    tap("计算机基础")
    d.tap("下一页", timeout=35)
    tap("8 bits")
    tap("提交测验")
    d.find_scrolled("本次成绩 · 5 / 5")
    d.back()
    print("PASS initial quiz result", flush=True)

    open_editor()
    edit("Memory", "Storage")
    tap("预览课件")
    time.sleep(1)
    d.screenshot("01-slide")
    tap("继续编辑")
    tap("下一页")
    edit("1 字节包含多少位？", "Two bytes in bits?")
    radios = [n for n in d.nodes() if n.get("class") == "android.widget.RadioButton"]
    d.tap_node(radios[1])
    d.screenshot("02-quiz")
    tap("返回")
    tap("继续编辑")
    state.unavailable = True
    tap("保存")
    d.find("保存服务暂不可用")
    assert state.writes == 1
    state.unavailable = False
    tap("保存")
    d.find("我的课程", timeout=30)
    expected = document()
    expected["stage"]["updatedAt"] += 1
    expected["scenes"][0]["content"]["canvas"]["elements"][0]["content"] = (
        '<p style="font-size:52px;color:#42318a">Storage</p>')
    expected["scenes"][1]["content"]["questions"][0].update(question="Two bytes in bits?", answer=["B"])
    actual = copy.deepcopy(state.document)
    for scene in actual["scenes"]:
        assert scene.pop("updatedAt") > 0
    assert actual == expected, actual
    assert state.writes == 2
    print("PASS retry, single PUT per tap, preserved document fields", flush=True)

    tap("计算机基础")
    d.find("Two bytes in bits?", timeout=30)
    tap("16 bits")
    tap("提交测验")
    d.find_scrolled("本次成绩 · 5 / 5")
    d.screenshot("03-regrade")
    d.back()
    d.start(restart=True)
    d.find("刷新", timeout=35)
    open_editor()
    d.find("Storage")
    edit("Storage", "Conflict")
    state.document["stage"]["updatedAt"] += 1
    tap("保存")
    d.find("未覆盖其他修改")
    d.find("Conflict")
    d.screenshot("04-conflict")
    assert state.writes == 2
    tap("返回")
    tap("放弃修改")
    state.document["outline"]["generationComplete"] = False
    tap("管理")
    tap("编辑课程")
    d.find("课程尚未生成完成")
    assert state.writes == 2
    print("PASS regrade, restart, conflict, discard and incomplete course guard", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--extended", action="store_true")
    args = parser.parse_args()
    device = Device(args)
    with ThreadingHTTPServer(("127.0.0.1", 0), EditorFixture) as server:
        server.document = document()
        server.cards = [{"id": "a", "name": "计算机基础", "sceneCount": 2}]
        server.folders = []
        server.failure = server.writes = 0
        server.unavailable = False
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        device.adb("reverse", port, port)
        try:
            verify(device, server, args.extended)
        finally:
            device.adb("reverse", "--remove", port)
            server.shutdown()
