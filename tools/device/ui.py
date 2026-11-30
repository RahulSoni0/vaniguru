#!/usr/bin/env python3
"""Tiny uiautomator helper for the demo emulator: list on-screen text, or tap an element by text.
Usage: python3 tools/device/ui.py list | tap "<text or content-desc>"   (VANIGURU_SERIAL overrides)"""
import os, re, subprocess, sys, xml.etree.ElementTree as ET

def _adb_path() -> str:
    """The SDK's adb (same one the shell scripts use); a second adb version restarts the server."""
    import os, shutil
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else (shutil.which("adb") or "adb"))

ADB = [_adb_path(), "-s", os.environ.get("VANIGURU_SERIAL", "emulator-5580")]

def nodes():
    subprocess.run(ADB + ["shell", "uiautomator", "dump", "/sdcard/ui.xml"], capture_output=True)
    xml = subprocess.run(ADB + ["exec-out", "cat", "/sdcard/ui.xml"], capture_output=True).stdout.decode("utf-8", "replace")
    for n in ET.fromstring(xml).iter("node"):
        yield n.get("text", ""), n.get("content-desc", ""), [int(x) for x in re.findall(r"\d+", n.get("bounds", ""))]

if sys.argv[1] == "list":
    for t, d, b in nodes():
        if t or d: print(repr(t), repr(d), b)
else:
    for t, d, b in nodes():
        if sys.argv[2] in (t, d) and len(b) == 4:
            subprocess.run(ADB + ["shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)])
            print("tapped", sys.argv[2]); sys.exit(0)
    print("not found:", sys.argv[2]); sys.exit(1)
