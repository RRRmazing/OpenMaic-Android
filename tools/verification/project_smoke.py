"""Run on a dedicated emulator. Uses a local study and never starts external processes."""
import argparse
import json
import threading
import uuid
from http.server import ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

from android_smoke import Device
from editor_smoke import EditorFixture, document


def seed():
    return dict(title="设计名片", description="制作个人介绍", status="active", uiPhase="hero",
                language="zh", proficiency="beginner", tags=[], roles=[dict(id="t", type="instructor", name="导师")],
                threads=[dict(agentId="t", messages=[])], submissions=[], evaluations=[], engagementEvents=[],
                milestones=[dict(id="m", title="写下目标", status="active", order=0, microtasks=[
                    dict(id="one", title="介绍自己", order=0, status="todo", hints=[], assignee="user")])])


class ProjectFixture(EditorFixture):
    def do_GET(self):
        s = self.server
        v = s.view
        url = urlsplit(self.path)
        if not url.path.startswith(("/api/pbl", "/api/sandbox")):
            return super().do_GET()
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        if url.path == "/api/sandbox/capabilities":
            if self.headers.get("x-openmaic-sandbox") != "1":
                return self.reply(403, dict(success=False, error=dict(code="SANDBOX_CSRF")))
            return self.reply(200, dict(success=True, data=dict(files=dict(text=True), storage=dict(available=True),
                                                                 preview=dict(browser=True))))
        params = parse_qs(url.query)
        assert params["id"] == [v["id"]]
        if url.path == "/api/pbl/v3/workspace":
            return self.reply(200, dict(revision=v["revision"], environmentId=v["environmentId"],
                                        epoch=5, canEdit=True, planning=False))
        if url.path == "/api/pbl/v3/report":
            assert v["reportAvailable"]
            return self.reply(200, dict(studyId=v["id"], milestones=v["milestones"],
                                        summary=dict(completedMilestones=1, totalMilestones=1, concepts=["事件响应"]),
                                        outcomes=[dict(milestoneId="m", tests="passed", quiz=dict(total=1, score=1))],
                                        analysis=dict(status="ready", findings=[dict(title="验证通过", detail="已完成页面交互")])))
        if "file" in params:
            assert params["file"] == ["src/card.html"]
            return self.reply(200, dict(text=s.source, hash="observed-v1"))
        return self.reply(200, v)

    def do_POST(self):
        s = self.server
        v = s.view
        assert "anonymous_id=library-test" in self.headers.get("Cookie", "")
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/api/pbl/v2/task/update":
            if body["action"] == "complete_pending_task":
                project = body["project"]
                pending = project.pop("pendingTaskCompletion")
                assert pending["microtaskId"] == "one" and pending["evidence"]["path"] == "submission_passed"
                project["milestones"][0]["status"] = "completed"
                project["milestones"][0]["microtasks"][0]["status"] = "completed"
                project["status"] = "completed"
                s.confirmed = True
                return self.reply(200, dict(success=True, project=project))
            assert body["action"] == "start" and body["microtaskId"] == "one"
            project = body["project"]
            project["milestones"][0]["microtasks"][0]["status"] = "in_progress"
            return self.reply(200, dict(success=True, project=project))
        if self.path in ("/api/pbl/v2/instructor", "/api/pbl/v2/evaluate"):
            assert body["project"]["submissions"][0]["content"] == "Android"
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            if "userMessage" in body:
                assert body["userMessage"] == "Help"
                self.wfile.write(b'event: token\ndata: {"delta":"Good start"}\n\n')
            else:
                assert body["project"]["threads"][0]["messages"][-1]["content"] == "Good start"
                assert body["kind"] == "task"
                score = 60 if body["project"]["evaluations"] else 59
                rating = dict(kind="task", score=score, microtaskId="one",
                              feedback="Great work" if score == 60 else "Keep trying")
                payload = {"patch": dict(kind="evaluation", evaluation=rating)}
                self.wfile.write(f"event: project_patch\ndata: {json.dumps(payload)}\n\n".encode())
            self.wfile.write(b'event: done\ndata: {}\n\n')
            return
        if self.path == "/api/pbl/v3/application":
            assert body["action"] == "open" and body["epoch"] == 5 and body["revision"] == v["revision"]
            assert body["studyId"] == v["id"] and body["environmentId"] == v["environmentId"]
            return self.reply(200, dict(state="running", preview=dict(url="http://untrusted.invalid/#test")))
        assert self.path == "/api/pbl/v3"
        if body["action"] == "open":
            assert body == dict(action="open", stageId="a", sceneId="s")
            s.opens += 1
            return self.reply(200, v)
        assert body["studyId"] == v["id"]
        cmd = body["command"]
        key = str(uuid.UUID(cmd["id"]))
        assert key not in s.ids and cmd["revision"] == v["revision"]
        s.ids.add(key)
        action = cmd["type"]
        if action == "prepare":
            v.update(environment=dict(ready=True, state="running"), needsOpening=True)
        elif action == "begin":
            v.update(needsOpening=False, messages=[dict(role="assistant", text="怎样验证按钮？")], actions=["chat"])
        elif action == "chat":
            assert cmd["text"] == "Click"
            v.update(messages=[dict(role="assistant", text="请完成验证")], actions=["quiz"],
                     questions=[dict(q="哪种操作会触发按钮？", options=["点击", "等待"])])
        elif action == "quiz":
            assert cmd["answers"] == [0]
            v.update(actions=["evaluate"], questions=[])
        elif action == "evaluate":
            v.update(actions=[], evaluation=dict(id="test-1", state="exited", stdout="1 test passed", stderr=""))
        elif action == "collect":
            assert cmd["evaluationId"] == "test-1"
            v.update(evaluation=None, actions=["next"])
        elif action == "next":
            v.update(actions=[], state=dict(status="completed"), reportAvailable=True)
        elif action == "save":
            assert cmd["expectedHash"] == "observed-v1" and cmd["path"] == "src/card.html" and cmd["text"] == "Hello"
            if not s.conflict:
                s.conflict = True
                return self.reply(409, {"error": "conflict"})
            s.source = cmd["text"]
        elif action == "checkpoint":
            assert s.source == "Hello"
            s.saved = True
        else:
            raise AssertionError(action)
        v["revision"] += 1
        return self.reply(200, dict(result={}, view=v))


def verify(d, s, mode):
    def tap(text):
        d.tap_scrolled(text, exact=True)

    def field(value):
        def editor():
            return next(n for n in d.nodes() if n.get("class") == "android.widget.EditText")

        d.tap_node(editor())
        for _ in range(3):
            d.replace(value)
            if editor().get("text") == value:
                d.back()
                return
        raise AssertionError("The emulator did not replace the entire input")

    def enter():
        tap("实践课程")
        tap("进入项目")

    d.start(restart=True)
    d.tap("设置", exact=True, timeout=50)
    field(f"http://127.0.0.1:{s.server_port}")
    tap("连接")
    d.find("刷新", timeout=30)
    enter()
    if mode == "legacy":
        tap("开始任务")
        d.find("记录成果")
        field("Android")
        tap("记录成果")
        d.find("最近成果")
        field("Help")
        tap("发送给导师")
        d.find("Good start")
        tap("评价任务")
        d.find_scrolled("Keep trying")
        assert all(n.get("text") != "确认完成" for n in d.nodes())
        tap("评价任务")
        d.find_scrolled("Great work")
        d.start(restart=True)
        d.find("实践课程", timeout=40)
        enter()
        d.find("确认完成")
        d.screenshot("06-legacy")
        tap("确认完成")
        d.find("项目总评")
        assert s.confirmed
        print("PASS V2 start, submission, named SSE, 59/60 threshold, restart and confirmation")
    elif mode == "sandbox":
        tap("沙箱")
        d.find("src/card.html")
        d.screenshot("04-sandbox")
        tap("src/card.html")
        tap("隔离预览")
        d.find("查看源码")
        d.screenshot("05-preview")
        tap("查看源码")
        field("Hello")
        tap("保存文件")
        d.find("未自动重试")
        assert s.source != "Hello" and s.conflict
        d.find("Hello")
        tap("保存文件")
        tap("保存检查点")
        d.find("检查点已保存")
        tap("运行应用并申请预览")
        d.find("已拒绝非隔离")
        assert s.saved
        print("PASS policy, file preview, guarded save, conflict retention, checkpoint and insecure URL refusal")
    else:
        tap("准备沙箱")
        tap("启动导师")
        d.find("怎样验证按钮")
        field("Click")
        d.screenshot("01-mentor")
        tap("发送给导师")
        tap("点击")
        tap("提交测验")
        tap("运行评测")
        d.find("1 test passed")
        d.screenshot("02-evaluation")
        tap("收取结果")
        tap("下一步")
        d.find("项目已完成")
        tap("退出项目")
        tap("进入项目")
        tap("报告")
        d.find("验证通过")
        assert s.opens == 2 and len(s.ids) == 7
        d.screenshot("03-report")
        print("PASS prepare, mentor, quiz, evaluate, collect, next, reopen and report")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("mode", choices=["study", "sandbox", "legacy"])
    args = parser.parse_args()
    device = Device(args)
    with ThreadingHTTPServer(("127.0.0.1", 0), ProjectFixture) as server:
        server.document = document()
        ref = dict(projectV2=seed()) if args.mode == "legacy" else dict(projectV3=dict(id="card", version="1.0.0"))
        server.document["stage"]["name"] = "实践课程"
        server.document["scenes"] = [dict(id="s", stageId="a", title="制作名片", order=0,
                                          type="pbl", content=dict(type="pbl", **ref), actions=[])]
        server.cards = [dict(id="a", name="实践课程", sceneCount=1)]
        server.folders = []
        server.failure = server.opens = 0
        server.conflict = server.saved = False
        server.ids = set()
        server.source = "<h1>My Card</h1><button>Click</button>"
        server.view = dict(id=str(uuid.uuid4()), revision=1, title="制作名片", actions=["edit"],
                           environmentId=str(uuid.uuid4()), environment=dict(ready=args.mode == "sandbox"),
                           milestones=[dict(id="m", title="按钮交互", goal="完成首次点击验证", status="completed")],
                           state=dict(status="active", position=dict(milestoneId="m")),
                           application=dict(title="个人名片", description="查看运行效果"), files=["src/card.html"])
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        device.adb("reverse", port, port)
        try:
            verify(device, server, args.mode)
        finally:
            device.adb("reverse", "--remove", port)
            server.shutdown()
