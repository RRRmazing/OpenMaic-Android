"""Settings, guest-scoped model changes and offline copies on a dedicated emulator."""
import argparse
import json
import threading
import time
from http.server import ThreadingHTTPServer

from android_smoke import Device, verify_classroom_controls
from folder_smoke import Library


class GuideDevice(Device):
    def tap(self, text, exact=False, timeout=15):
        # An offline copy has the same title, prefixed with 本机. It cannot open a discussion.
        if text == "5 分钟学会用 OpenMAIC":
            return self.tap_scrolled("内置入门课")
        return super().tap(text, exact, timeout)


class SettingsFixture(Library):
    def handle_settings(self):
        if self.path != "/api/model-config":
            return super().handle_api()
        if "anonymous_id=library-test" not in self.headers.get("Cookie", ""):
            return self.reply(401, {})
        state = self.server
        if state.failure:
            return self.reply(state.failure, {})
        if self.command == "PUT":
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            state.writes.append(body)
            if len(state.writes) == 1:
                state.revision = 3
                return self.reply(409, {"error": {"message": "Conflict"}})
            state.revision += 1
        choices = [dict(id="alpha"), dict(id="beta")]
        if state.large:
            choices.extend(dict(id=f"extra-{index:02d}") for index in range(1, 32))
        active = state.revision == 4
        slot = dict(slot="chat", capability="chat", locked=False, configOnly=False,
                    effective=dict(status="assigned", providerId="demo", modelId="beta" if active else "alpha"))
        if active:
            slot["assignment"] = "demo:beta"
        self.reply(200, dict(revision=state.revision, slots=[
            slot, dict(slot="tts", capability="tts", locked=True, effective=dict(status="disabled"))],
            providers=[dict(id="demo", capabilities=dict(chat=dict(models=choices)))]))

    def do_POST(self):
        if self.path != "/api/chat/pi":
            return super().handle_api()
        self.rfile.read(int(self.headers["Content-Length"]))
        self.server.turns += 1
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        if self.server.turns == 2:
            time.sleep(12)
        try:
            for speaker, content in [("老师", "叶片通过叶绿素吸收光能"), ("同学", "我想比较同一株植物")]:
                message = str(self.server.turns) + speaker
                for kind, data in [("agent_start", dict(messageId=message, agentName=speaker)),
                                   ("text_delta", dict(messageId=message, content=content))]:
                    event = json.dumps(dict(type=kind, data=data))
                    self.wfile.write(f"data: {event}\n\n".encode())
            self.wfile.write(b'data: {"type":"done"}\n\n')
        except ConnectionError:
            if self.server.turns != 2:
                raise
            print("PASS client closed the delayed response")

    do_GET = do_PUT = handle_settings


def connect(d, server):
    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    d.tap_node(next(n for n in d.nodes() if n.get("class") == "android.widget.EditText"))
    d.replace(f"http://127.0.0.1:{server.server_port}")
    d.back()
    d.tap("连接", exact=True)
    d.find("刷新", exact=True, timeout=35)


def models(d, server):
    d.tap("设置", exact=True)
    d.screenshot("01-settings")
    d.tap("模型与媒体")
    d.find("只读")
    d.screenshot("02-models")
    for attempt in range(2):
        d.tap("选择模型")
        d.tap("demo:beta", exact=True)
        d.tap("保存选择")
        if not attempt:
            d.find("配置已变化")
            d.screenshot("03-conflict")
            assert len(server.writes) == 1
            d.tap("刷新配置")
    d.find("demo:beta", exact=True)
    d.screenshot("04-saved")
    d.tap("选择模型")
    d.tap("恢复继承")
    d.tap("保存选择")
    d.find("demo:alpha", exact=True)
    change = dict(kind="slots", set={"chat": "demo:beta"})
    assert server.writes == [dict(revision=None, change=change), dict(revision=3, change=change),
                             dict(revision=4, change=dict(kind="slots", clear=["chat"]))], server.writes
    print("PASS visitor session, locked slot, one-shot conflict, reload, assignment and inheritance")
    server.large = True
    d.tap("刷新配置")
    d.tap("选择模型")
    d.find("搜索模型")
    d.tap_scrolled("显示更多模型")
    d.find_scrolled("demo:extra-31")
    d.screenshot("05-catalogue")
    d.tap("返回", exact=True)
    assert len(server.writes) == 3
    print("PASS model 33 visible, browsing made no write")
    server.failure = 404
    d.tap("刷新配置")
    d.find("当前服务未开放")
    d.screenshot("05-unavailable")
    server.failure = 403
    d.tap("刷新配置")
    d.find("访问被拒绝")
    d.screenshot("06-denied")
    print("PASS unavailable service and access denied")


def voice(d):
    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    d.tap("语音偏好")
    d.tap("恢复默认语音")
    for i in range(2):
        d.tap_node([n for n in d.nodes() if n.get("checkable") == "true"][i])
    d.tap("1.25×", exact=True)
    d.tap("1.2×", exact=True)
    d.screenshot("07-voice")
    d.start(restart=True)
    d.tap("内置入门课", timeout=45)
    d.tap("目录", exact=True)
    d.tap("OpenMAIC 是什么")
    d.find("取消静音")
    d.find("1.25×", exact=True)
    d.screenshot("08-classroom")
    d.tap("‹ 课程", exact=True)
    d.tap("设置", exact=True)
    d.tap("语音偏好")
    checks = [n.get("checked") for n in d.nodes() if n.get("checkable") == "true"]
    assert checks[:2] == ["true", "true"]
    d.tap("恢复默认语音")
    d.tap("返回", exact=True)
    d.tap_scrolled("English")
    d.find("Settings", exact=True)
    d.screenshot("09-english")
    d.tap_scrolled("中文", exact=True)
    d.find("语音偏好")
    print("PASS voice defaults after restart, reset and bilingual settings")


def download(d):
    d.start(restart=True)
    d.tap("内置入门课", timeout=45)
    d.tap("导出", exact=True)
    d.tap("课堂包")
    d.find("保存离线副本")
    d.screenshot("10-download")
    d.tap("保存离线副本")
    d.find("已保存离线副本", timeout=60)
    d.tap("‹ 课程", exact=True)
    d.find_scrolled("本机 · 5")
    d.screenshot("11-library")
    print("PASS local archive saved and listed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("mode", choices=["voice", "models", "download", "controls"])
    args = parser.parse_args()
    device = GuideDevice(args)
    if args.mode in ("models", "controls"):
        with ThreadingHTTPServer(("127.0.0.1", 0), SettingsFixture) as service:
            service.cards, service.folders, service.writes = [], [], []
            service.large = False
            service.failure = 0
            service.revision = None
            threading.Thread(target=service.serve_forever, daemon=True).start()
            port = f"tcp:{service.server_port}"
            device.adb("reverse", port, port)
            try:
                connect(device, service)
                if args.mode == "models":
                    models(device, service)
                else:
                    service.turns = 0
                    verify_classroom_controls(device)
                    assert service.turns == 2
            finally:
                device.adb("reverse", "--remove", port)
                service.shutdown()
    elif args.mode == "voice":
        voice(device)
    else:
        download(device)
