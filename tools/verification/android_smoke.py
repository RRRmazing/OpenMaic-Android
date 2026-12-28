"""Drive a running debug app on a dedicated Android emulator using ADB."""
import argparse
import re
import subprocess
import time
import tempfile
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "org.openmaic.mobile"


class Device:
    def __init__(self, args):
        self.command = [args.adb, "-P", str(args.adb_port), "-s", args.serial]
        self.output = Path(args.output)

    def adb(self, *parts, timeout=35):
        return subprocess.check_output(self.command + list(parts), timeout=timeout)

    def shell(self, *parts):
        return self.adb("shell", *map(str, parts))

    def nodes(self):
        for _ in range(3):
            try:
                result = self.shell("uiautomator", "dump", "--compressed", "/sdcard/openmaic-smoke.xml")
            except subprocess.CalledProcessError as error:
                if error.returncode != 137:
                    raise
                time.sleep(.4)
                continue
            if b"dumped to" in result:
                xml = self.adb("exec-out", "cat", "/sdcard/openmaic-smoke.xml")
                return list(ET.fromstring(xml).iter("node"))
        raise AssertionError("The Android accessibility tree is unavailable")

    def find(self, text, timeout=15, exact=False):
        end = time.monotonic() + timeout
        while True:
            nodes = self.nodes()
            for node in nodes:
                candidates = (node.get("text", ""), node.get("content-desc", ""))
                if any((candidate == text if exact else text in candidate) for candidate in candidates):
                    return node
            if time.monotonic() >= end:
                visible = [n.get("text") for n in nodes if n.get("text")]
                raise AssertionError(f"{text!r} not found. Visible: {visible}")
            time.sleep(.3)

    def tap(self, text, exact=False, timeout=15):
        self.tap_node(self.find(text, timeout=timeout, exact=exact))

    def tap_node(self, node):
        x, y, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        self.shell("input", "tap", (x + right) // 2, (y + bottom) // 2)
        time.sleep(.5)

    def enter(self, value):
        self.shell("input", "text", value.replace(" ", "%s"))
        time.sleep(.3)

    def replace(self, value):
        self.shell("input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * 50)
        self.enter(value)

    def back(self):
        self.shell("input", "keyevent", 4)
        time.sleep(.5)

    def screenshot(self, name):
        time.sleep(.6)
        self.output.mkdir(parents=True, exist_ok=True)
        data = self.adb("exec-out", "screencap", "-p")
        assert data.startswith(b"\x89PNG")
        (self.output / f"{name}.png").write_bytes(data)

    def orientation(self, value):
        self.shell("settings", "put", "system", "accelerometer_rotation", 0)
        self.shell("settings", "put", "system", "user_rotation", value)
        time.sleep(1)

    def start(self, *, restart=False):
        self.shell("input", "keyevent", "KEYCODE_WAKEUP")
        self.shell("wm", "dismiss-keyguard")
        if restart:
            self.shell("am", "force-stop", PACKAGE)
        self.shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")

    def scroll(self):
        root = self.nodes()[0]
        _, _, width, height = map(int, re.findall(r"\d+", root.get("bounds")))
        self.shell("input", "swipe", width // 2, int(height * .76), width // 2, int(height * .39), 350)
        time.sleep(.5)

    def tap_scrolled(self, text, exact=False):
        self.tap_node(self.find_scrolled(text, exact=exact))

    def find_scrolled(self, text, exact=False):
        for _ in range(6):
            try:
                return self.find(text, timeout=.1, exact=exact)
            except AssertionError:
                self.scroll()
        return self.find(text, exact=exact)


def offline(device):
    device.orientation(0)
    device.start(restart=True)
    device.find("今天想学什么")
    device.screenshot("01-home")
    device.tap("5 分钟学会用 OpenMAIC")
    device.tap("目录", exact=True)
    device.tap("OpenMAIC 是什么")
    device.find("讲解 · 1/7")
    device.find("新手入门")
    device.screenshot("02-slide")
    device.tap("▶ 讲解")
    device.find("暂停")
    device.screenshot("03-narration")
    device.tap("暂停")
    device.tap("静音", exact=True)
    device.find("取消静音")
    device.tap("1.0×", exact=True)
    device.tap("1.5×", exact=True)
    device.find("1.5×", exact=True)
    print("PASS Guide slide, narration controls, speed and mute", flush=True)

    device.tap("笔记", exact=True)
    device.tap_node(next(node for node in device.nodes() if node.get("class") == "android.widget.EditText"))
    device.replace("Android verification note")
    device.back()
    device.tap("讨论", exact=True)
    device.tap_node(next(node for node in device.nodes() if node.get("class") == "android.widget.EditText"))
    device.replace("Keep this draft")
    device.back()
    device.tap("目录", exact=True)
    device.tap("上课怎么上")
    device.find("互动 · 4/7")
    device.screenshot("04-interactive")
    device.tap("1x", exact=True)
    device.find("1.5x", exact=True)
    device.screenshot("05-interactive-changed")
    device.tap("讨论", exact=True)
    device.find("Keep this draft")
    device.tap("笔记", exact=True)
    device.find("Android verification note")
    device.orientation(1)
    device.find("课堂笔记")
    device.find("互动 · 4/7")
    device.screenshot("06-landscape")
    device.orientation(0)
    device.tap("课堂", exact=True)
    device.tap("沉浸", exact=True)
    device.find("退出沉浸")
    device.tap("退出沉浸")
    print("PASS Live widget, note and discussion draft, landscape and immersive", flush=True)

    device.tap("目录", exact=True)
    device.tap("三道小题")
    try:
        device.find("参考答案", timeout=.1)
        device.tap_scrolled("重新作答")
        device.tap("目录", exact=True)
        device.tap("三道小题")
    except AssertionError:
        pass
    device.tap_scrolled("一个短短的主题")
    device.tap_scrolled("第 1 页好了")
    device.tap_scrolled("自己到「编辑」")
    device.tap_scrolled("提交测验")
    finish_offline(device)


def finish_offline(device):
    device.find_scrolled("20 / 30 分")
    device.screenshot("07-quiz")
    device.tap("完成课堂", exact=True)
    device.find("课堂完成", exact=True)
    device.find("20 / 30 分")
    device.screenshot("08-completed")
    device.tap("返回课程库", exact=True)
    device.start(restart=True)
    device.tap("5 分钟学会用 OpenMAIC")
    device.find("测验 · 7/7")
    device.find("参考答案")
    device.tap("笔记", exact=True)
    device.find("Android verification note")
    print("PASS 20/30 scoring, completion, progress and notes after app restart", flush=True)


def online(device, address, code, model_fixture):
    device.orientation(0)
    device.start(restart=True)
    device.tap("设置", exact=True)
    editables = [node for node in device.nodes() if node.get("class") == "android.widget.EditText"]
    device.tap_node(editables[0])
    device.replace("http://example.invalid:3300")
    device.back()
    device.tap("连接", exact=True)
    device.find("调试版仅允许", timeout=15)
    editables = [node for node in device.nodes() if node.get("class") == "android.widget.EditText"]
    device.tap_node(editables[0])
    device.replace(address)
    editables = [node for node in device.nodes() if node.get("class") == "android.widget.EditText"]
    device.tap_node(editables[1])
    device.enter("wrong-code")
    device.back()
    device.tap("连接", exact=True)
    device.find("Invalid access code", timeout=45)
    password = [node for node in device.nodes() if node.get("class") == "android.widget.EditText"][1]
    device.tap_node(password)
    device.shell("input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * 20)
    device.enter(code)
    device.back()
    device.tap("连接", exact=True)
    device.find("我的课程", timeout=75)
    device.find("刷新", exact=True)

    with tempfile.TemporaryDirectory() as directory:
        material = Path(directory) / "android-openmaic-source.txt"
        material.write_text("Leaves transform light energy into chemical energy.", encoding="utf-8")
        device.adb("push", str(material), "/sdcard/Download/android-openmaic-source.txt")
    device.tap("添加资料")
    try:
        device.tap("android-openmaic-source.txt", exact=True, timeout=6)
    except AssertionError:
        device.tap("Show roots", timeout=6)
        device.tap("Downloads", exact=True)
        device.tap("android-openmaic-source.txt", exact=True)
    verify_online_course(device, model_fixture)


def verify_online_course(device, model_fixture):
    device.find("添加资料")
    device.find("android-openmaic-source.txt")

    device.tap("光合作用", exact=True)
    device.tap("互动实验", exact=True)
    if model_fixture:
        control = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        def model_state(name):
            request = urllib.request.Request(model_fixture + "/test/" + name, data=b"", method="POST")
            with control.open(request, timeout=8) as response:
                assert response.status == 204
        model_state("pause-outline")
        try:
            device.tap("生成课堂")
            device.find("生成已暂停", timeout=150)
            device.screenshot("09a-paused")
        finally:
            model_state("resume-outline")
        device.tap("重试", exact=True)
    else:
        device.tap("生成课堂")
    device.find("等待确认大纲", timeout=150)
    device.start(restart=True)
    device.find("我的课程")
    device.tap("等待确认大纲")
    device.find("确认并生成")
    editable = next(node for node in device.nodes() if node.get("class") == "android.widget.EditText")
    device.tap_node(editable)
    device.replace("Leaves and light")
    device.back()
    device.screenshot("09-outline")
    device.tap("确认并生成")
    device.find("进入课堂", timeout=180)
    device.tap("进入课堂")
    device.find("Leaves and light")
    device.find("叶片如何储存光能")
    device.screenshot("10-generated")
    device.tap("目录", exact=True)
    device.tap("光照实验", exact=True)
    device.find("弱光", exact=True)
    device.tap("增加光照", exact=True)
    device.find("强光", exact=True)
    device.screenshot("10b-generated-widget")
    device.tap("目录", exact=True)
    device.tap("Leaves and light", exact=True)
    print("PASS Android access code, document picker, upload, outline edit and real generated course", flush=True)

    device.tap("讨论", exact=True)
    device.tap_node(next(node for node in device.nodes() if node.get("class") == "android.widget.EditText"))
    device.replace("Please draw a board note")
    device.back()
    device.tap("发送", exact=True)
    device.find("课堂白板", timeout=100)
    device.find("光能 → 化学能")
    device.screenshot("11-whiteboard")
    device.tap("关闭", exact=True)
    device.find("叶片通过叶绿素吸收光能", timeout=100)
    device.find("叶片的作用")
    device.screenshot("12-discussion")
    print("PASS Real Pi streaming, rendered whiteboard and suggested reply in Android", flush=True)

    verify_generated_quiz(device, model_fixture)


def verify_generated_quiz(device, model_fixture):
    device.tap("目录", exact=True)
    device.tap("理解检查")
    device.find_scrolled("10 分 · 简答")
    device.tap("目录", exact=True)
    device.tap("理解检查")
    device.tap_scrolled("光能", exact=True)
    device.tap_scrolled("回答")
    device.replace("Grade while navigating: absorbs light energy" if model_fixture else "Absorbs light energy")
    device.back()
    device.tap_scrolled("提交测验")
    visible = [node.get("text", "") for node in device.nodes()]
    assert not any("正在评分" in text or "本次成绩" in text for text in visible), (
        "The quiz started grading with an empty multiple-choice answer"
    )
    device.tap("目录", exact=True)
    device.tap("理解检查")
    device.tap_scrolled("水", exact=True)
    device.tap_scrolled("二氧化碳", exact=True)
    device.tap_scrolled("提交测验")
    if model_fixture:
        device.find("正在评分", timeout=5)
        device.tap("目录", exact=True)
        device.tap("理解检查")
    device.find_scrolled("28 / 30 分")
    device.screenshot("13-mixed-quiz")
    device.tap("‹ 课程")
    device.find("光合作用验证课")
    device.tap("管理", exact=True)
    device.tap("重命名", exact=True)
    field = next(node for node in device.nodes() if node.get("class") == "android.widget.EditText")
    device.tap_node(field)
    device.replace("Verified classroom")
    device.back()
    device.tap("保存", exact=True)
    device.find("Verified classroom", timeout=45)
    device.tap("管理", exact=True)
    device.tap("删除", exact=True)
    device.find("删除课程")
    device.tap("删除", exact=True)
    device.find("我的课程")
    print("PASS Android single/multiple/short answer scoring and real course rename/delete", flush=True)


def verify_classroom_controls(device):
    device.start(restart=True)
    device.tap("设置", exact=True)
    switch = next(node for node in device.nodes() if node.get("checkable") == "true")
    if switch.get("checked") != "true":
        device.tap_node(switch)
    device.tap("关闭", exact=True)
    device.start(restart=True)
    device.tap("设置", exact=True)
    assert next(node for node in device.nodes() if node.get("checkable") == "true").get("checked") == "true"
    device.screenshot("14-dark-settings")
    device.tap("关闭", exact=True)
    device.tap("5 分钟学会用 OpenMAIC")
    device.tap("讨论", exact=True)
    field = next(node for node in device.nodes() if node.get("class") == "android.widget.EditText")
    device.tap_node(field)
    device.replace("Compare sunlight and shade")
    device.back()
    device.tap("发起讨论", exact=True)
    try:
        # The fixture can delay this round if a prior cancellation is in history.
        device.find("课堂白板", timeout=20)
        device.tap("关闭", exact=True)
    except AssertionError:
        pass
    device.find("发送", exact=True, timeout=45)
    device.find("叶片通过叶绿素吸收光能")
    device.find("我想比较同一株植物")
    device.screenshot("15-roundtable")
    device.tap_node(next(node for node in device.nodes() if node.get("class") == "android.widget.EditText"))
    # Keep the fixture trigger, but distinguish this turn from restored messages.
    stop_prompt = f"Stop this stream {time.time_ns()}"
    device.enter(stop_prompt)
    device.back()
    device.tap("发送", exact=True)
    device.tap("停止", exact=True)
    device.find("发送", exact=True)
    time.sleep(15)
    visible = [node.get("text", "") for node in device.nodes()]
    stopped_at = visible.index(stop_prompt)
    assert not any("叶片通过叶绿素吸收光能" in text for text in visible[stopped_at + 1:]), (
        "A stopped reply was still presented"
    )
    print("PASS Persistent dark theme, two speakers in a roundtable, stopped reply stays cancelled", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--output", default=".android-test/screens")
    parser.add_argument("--server", default="http://10.0.2.2:3300")
    parser.add_argument("--access-code", default="openmaic-local-verification-2026")
    parser.add_argument("--model-fixture", default="")
    parser.add_argument("mode", choices=["offline", "offline-finish", "online", "online-picker", "controls", "nodes", "tap"])
    parser.add_argument("text", nargs="?")
    args = parser.parse_args()
    device = Device(args)
    if args.mode == "offline":
        offline(device)
    elif args.mode == "offline-finish":
        finish_offline(device)
    elif args.mode == "online":
        online(device, args.server, args.access_code, args.model_fixture)
    elif args.mode == "online-picker":
        device.tap("android-openmaic-source.txt", exact=True)
        verify_online_course(device, args.model_fixture)
    elif args.mode == "controls":
        verify_classroom_controls(device)
    elif args.mode == "nodes":
        for node in device.nodes():
            if node.get("text") or node.get("content-desc"):
                print(node.get("text"), node.get("content-desc"), node.get("bounds"))
    else:
        device.tap(args.text)


if __name__ == "__main__":
    main()
