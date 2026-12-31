"""SAF round trip on a dedicated English Android emulator. No server required."""
import argparse
import json
import tempfile
import time
from pathlib import Path
import zipfile
import xml.etree.ElementTree as ET

from android_smoke import Device


FORMATS = {"pptx": "演示文稿", "html": "离线网页", "txt": "课程讲稿", "mp4": "字幕视频", "maic.zip": "课堂包"}


def check(path, kind):
    if kind == "maic.zip":
        with zipfile.ZipFile(path) as z:
            assert z.testzip() is None
            data = json.loads(z.read("manifest.json"))
            assert data["formatVersion"] == 1 and len(data["scenes"]) == 7
            assert "id" not in data["stage"]
            assert len(data["mediaIndex"]) == 19
            for scene in data["scenes"]:
                for a in scene["actions"]:
                    if a["type"] == "speech":
                        assert "audioUrl" not in a and "audioId" not in a
                        assert a["audioRef"] in data["mediaIndex"] and z.read(a["audioRef"])
    elif kind == "pptx":
        with zipfile.ZipFile(path) as z:
            assert z.testzip() is None
            for item in z.namelist():
                if item.endswith((".xml", ".rels")):
                    ET.fromstring(z.read(item))
            for n in range(1, 8):
                assert len(z.read(f"ppt/media/page{n}.png")) > 6000
            assert len({z.getinfo(f"ppt/media/page{n}.png").CRC for n in range(1, 8)}) == 7
    elif kind == "mp4":
        data = path.read_bytes()
        assert data[4:8] == b"ftyp" and b"moov" in data and b"avc1" in data and len(data) > 50000
    else:
        text = path.read_text(encoding="utf8")
        assert "大家好，我是林老师" in text and "三道小题" in text
        if kind == "html":
            assert text.count("<section ") == 7 and text.count("<audio ") == 19
            assert text.count("data:text/html;base64,") == 5
    print("PASS", kind, path.stat().st_size, "bytes")


def documents(d):
    return set(d.shell("ls", "-1", "/sdcard/Download").decode().splitlines())


def save(d, kind):
    before = documents(d)
    d.tap(FORMATS[kind])
    d.tap("选择保存位置")
    d.tap("SAVE", exact=True, timeout=45)
    d.find("已保存 · " + FORMATS[kind], timeout=150)
    d.screenshot("saved-" + kind)
    created = [f for f in documents(d) - before if f.endswith("." + kind.split(".")[-1])]
    assert len(created) == 1, created
    dest = d.output / ("guide." + kind)
    with tempfile.TemporaryDirectory(dir=".") as folder:
        # The Windows adb client needs an ASCII local path. Keep the device name intact.
        tmp = Path(folder).resolve().relative_to(Path.cwd()) / "export.bin"
        d.adb("pull", "/sdcard/Download/" + created[0], str(tmp))
        dest.write_bytes(tmp.read_bytes())
    check(dest, kind)
    if kind == "txt":
        d.tap("系统分享", exact=True)
        time.sleep(2)
        assert b"ChooserActivity" in d.shell("dumpsys", "activity", "activities")
        d.screenshot("04-share")
        d.back()
        d.find("选择保存位置")
        print("PASS system chooser opened and dismissed without sending")
    return created[0]


def select(d, name):
    d.tap("导入 ZIP", timeout=35)
    d.find(name, timeout=45)
    d.tap_node(next(n for n in d.nodes() if n.get("text") == name and n.get("resource-id") == "android:id/title"))


def verify(d, modes):
    d.output.mkdir(parents=True, exist_ok=True)
    d.start(restart=True)
    if modes == ["invalid"]:
        d.find("导入 ZIP", timeout=45)
        name = f"unsupported-{int(time.time())}.zip"
        with tempfile.TemporaryDirectory(dir=".") as folder:
            path = Path(folder).resolve().relative_to(Path.cwd()) / name
            with zipfile.ZipFile(path, "w") as z:
                z.writestr("manifest.json", '{"formatVersion":99}')
            d.adb("push", str(path), "/sdcard/Download/" + name)
            d.shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                    "-d", "file:///sdcard/Download/" + name)
        select(d, name)
        d.find("仅支持课堂 ZIP v1")
        d.screenshot("05-invalid")
        print("PASS unsupported ZIP version refused")
        return
    d.tap("内置入门课", timeout=60)
    d.tap("导出", exact=True, timeout=40)
    d.find("选择保存位置")
    d.screenshot("01-formats")
    for mode in modes:
        filename = save(d, mode)
        if mode == "maic.zip":
            d.tap("关闭", exact=True)
            d.tap("‹ 课程", exact=True)
            select(d, filename)
            d.find("讲解 · 1/7", timeout=30)
            d.screenshot("02-import")
            d.start(restart=True)
            d.find("本机 · 5", timeout=45)
            d.screenshot("03-local")
            d.tap("本机 · 5")
            d.find("OpenMAIC 是什么")
            print("PASS ZIP import and reopen after restart")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("modes", choices=[*FORMATS, "invalid"], nargs="+")
    args = parser.parse_args()
    verify(Device(args), args.modes)
