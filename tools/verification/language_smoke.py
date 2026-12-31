"""Switch the dedicated emulator from Chinese to English and back without changing course content."""
import argparse

from android_smoke import Device


def verify(d):
    d.start(restart=True)
    d.tap("设置", exact=True, timeout=45)
    d.tap_scrolled("English", exact=True)
    d.tap("Close", exact=True)
    d.find("What will you learn today?")
    d.start(restart=True)
    d.find("Settings", exact=True, timeout=45)
    d.find("Courses", exact=True)
    d.screenshot("01-home")
    d.tap_scrolled("Offline guide")
    d.find("Export", exact=True)
    d.tap("Notes", exact=True)
    d.find("Class notes", exact=True)
    d.screenshot("02-class")
    d.tap("Export", exact=True)
    d.tap("Course ZIP")
    d.find("Save offline copy")
    d.screenshot("03-export")
    d.tap("Close", exact=True)
    d.tap("‹ Courses", exact=True)
    d.tap("Settings", exact=True)
    d.tap_scrolled("中文", exact=True)
    d.tap("关闭", exact=True)
    d.find("今天想学什么")
    d.screenshot("04-chinese")
    print("PASS English after restart, built-in guide, notes, export and return to Chinese")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, default=5037)
    verify(Device(parser.parse_args()))
