"""Verify removal on a dedicated debug emulator. Only remove copies created by this run."""
import argparse
import hashlib
import re
import time
import xml.etree.ElementTree as ET

from android_smoke import Device, PACKAGE


def copies(d):
    if "imported" not in d.shell("run-as", PACKAGE, "ls", "files").decode().splitlines():
        return set()
    raw = d.shell("run-as", PACKAGE, "ls", "files/imported").decode()
    return {path[:36] for path in raw.splitlines() if path.endswith(".zip")}


def state(d, identity):
    suffix = ":" + hashlib.sha256(("\n" + identity).encode()).hexdigest()
    xml = d.shell("run-as", PACKAGE, "cat", "shared_prefs/openmaic.xml")
    return {item.get("name").split(":")[0] for item in ET.fromstring(xml)
            if item.get("name", "").endswith(suffix)}


def save(d):
    d.tap("导出", exact=True)
    d.tap("课堂包")
    d.tap("保存离线副本")
    d.find("导出", exact=True, timeout=60)


def remove(d, identity):
    row = d.find_scrolled(identity[:8])
    assert "本机 · " in row.get("text", "")
    _, top, _, bottom = map(int, re.findall(r"\d+", row.get("bounds")))
    buttons = [node for node in d.nodes() if node.get("text") == "移除"]
    for button in buttons:
        _, y1, _, y2 = map(int, re.findall(r"\d+", button.get("bounds")))
        if top <= (y1 + y2) // 2 <= bottom:
            d.tap_node(button)
            break
    d.find("将移除「")
    assert identity[:8] in d.find("将移除「").get("text")
    d.screenshot("03-remove-" + identity[:8])
    d.tap("确认移除")
    time.sleep(1)


def verify(d):
    d.start(restart=True)
    d.tap_scrolled("内置入门课")
    d.find("导出", exact=True)
    before = copies(d)
    save(d)
    first, = copies(d) - before
    save(d)
    second, = copies(d) - before - {first}
    assert {"page", "notes"} <= state(d, first)
    assert {"page", "notes"} <= state(d, second)
    d.tap("‹ 课程", exact=True)
    d.find_scrolled(second[:8])
    d.screenshot("01-copies")
    d.tap_scrolled(second[:8])
    d.tap("目录", exact=True)
    d.tap("三道小题")
    d.tap_scrolled("一个短短的主题")
    d.tap("讨论", exact=True)
    d.tap_node(next(n for n in d.nodes() if n.get("class") == "android.widget.EditText"))
    d.replace("copy-test")
    d.back()
    d.screenshot("02-draft")
    assert {"quiz", "draft", "page", "notes"} <= state(d, second)
    print("PASS two new copies have distinct IDs, test copy has quiz, draft, notes and page")
    d.tap("‹ 课程", exact=True)
    remove(d, second)
    d.start(restart=True)
    d.find_scrolled(first[:8])
    assert copies(d) == before | {first}
    assert not state(d, second)
    assert {"page", "notes"} <= state(d, first)
    d.screenshot("04-retained")
    print("PASS removed file and learning data, retained same-title copy after restart")
    remove(d, first)
    assert copies(d) == before and not state(d, first)
    print("PASS pre-existing archives unchanged")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--output", required=True)
    verify(Device(parser.parse_args()))
