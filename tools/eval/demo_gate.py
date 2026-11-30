#!/usr/bin/env python3
"""PM demo gate V-11 on a device: Ohm's law answer (first audio, no trailing question), the
Electricity viva (tap → first audio and question 1, 6 items, the name said and in no log line),
and the Electricity Hinglish lesson (a doubt answered, resumed, the gap after "aage").
Writes artifacts/demo-gate-<serial>-<stamp>.json. Nothing on the phone is changed.

Usage:  python3 -I tools/eval/demo_gate.py --serial <device-serial>
"""
import argparse
import json
import os
import re
import shlex
import subprocess
import time
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RECEIVER = "com.vaniguru.app/.debug.DebugCommandReceiver"
NAME = "Riya"


def adb_path() -> str:
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else "adb")


class Dev:
    def __init__(self, serial):
        self.serial = serial
        self.all_log = []

    def adb(self, *a):
        return subprocess.run([adb_path(), "-s", self.serial, *a], capture_output=True, text=True).stdout

    def dbg(self, cmd, arg=""):
        quoted = '"' + arg.replace('"', '') + '"' if "'" in arg else shlex.quote(arg)
        self.adb("shell", f"am broadcast -n {RECEIVER} --es cmd {cmd} --es arg {quoted}")

    def clear(self):
        self.adb("logcat", "-c")

    def log(self):
        text = self.adb("logcat", "-d", "-v", "time", "VaniGuru:D", "LiteRtLlmEngine:D", "AndroidTtsEngine:D", "SherpaOnnxSttEngine:D",
                        "GemmaAudioSttEngine:D", "*:S")
        return text

    def wait(self, pattern, timeout=60):
        end = time.time() + timeout
        while time.time() < end:
            text = self.log()
            if re.search(pattern, text):
                return text
            time.sleep(0.4)
        return self.log()

    def keep(self, text):
        self.all_log.append(text)


def ts(line: str) -> float:
    m = re.match(r"(\d\d-\d\d) (\d\d:\d\d:\d\d\.\d+)", line)
    return datetime.strptime("2026-" + m.group(1) + " " + m.group(2), "%Y-%m-%d %H:%M:%S.%f").timestamp() if m else 0.0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--serial", required=True)
    p.add_argument("--only", default="", help="ohm, viva or lesson")
    args = p.parse_args()
    if args.serial == "emulator-5554":
        raise SystemExit("emulator-5554 is the owner's: never used")
    dev = Dev(args.serial)
    out = {"serial": args.serial}

    # 1. Ohm's law, three times (after one warm-up question: the first after a cold start is slower).
    ohm = []
    for _ in range(3 if args.only in ("", "ohm") else 0):
        dev.dbg("new_session"); time.sleep(3); dev.clear()
        dev.dbg("inject", "Ohm's law kya hai?")
        text = dev.wait(r"SMOKE state SPEAKING->(IDLE|FOLLOW_UP)", 60); dev.keep(text)
        fa = re.search(r"turn\.first_audio ms=(\d+)", text)
        ans = re.search(r'answer\.text text="(.*?)" sources', text)
        ohm.append({"first_audio_ms": int(fa.group(1)) if fa else None,
                    "ends_with_question": bool(ans and ans.group(1).rstrip().endswith("?")),
                    "answer": ans.group(1)[:160] if ans else ""})
        print("ohm", ohm[-1], flush=True)
    vals = sorted(o["first_audio_ms"] for o in ohm if o["first_audio_ms"])
    out["ohm"] = {} if not ohm else {"runs": ohm, "median_first_audio_ms": vals[len(vals) // 2] if vals else None,
                  "pass": bool(vals) and vals[len(vals) // 2] <= 4500 and not any(o["ends_with_question"] for o in ohm)}

    # 2. Electricity viva by taps after the name.
    if args.only not in ("", "viva"):
        return lesson_only(dev, out, args)
    dev.dbg("new_session"); time.sleep(3); dev.clear()
    dev.dbg("inject", "Viva lo"); dev.keep(dev.wait(r"viva\.intake step=name", 20))
    dev.dbg("inject", f"Mera naam {NAME} hai"); dev.keep(dev.wait(r"viva\.intake step=class", 20))
    dev.dbg("viva_pick", "class:10"); dev.keep(dev.wait(r"viva\.intake step=subject", 20))
    dev.dbg("viva_pick", "subject:Science"); text = dev.wait(r"viva\.intake step=chapter", 20); dev.keep(text)
    time.sleep(6)
    dev.clear()
    tap_at = time.time()
    dev.dbg("viva_pick", "chapter:10|Science|Science|11")
    text = dev.wait(r"viva\.item k=1/", 20)
    text = dev.wait(r"tts\.chunk index=[1-9]", 20)
    lines = text.splitlines()
    tap_line = next((l for l in lines if "DEBUG cmd=viva_pick" in l), None)
    first_chunk = next((l for l in lines if "tts.chunk index=0" in l), None)
    item1 = next((l for l in lines if "viva.item k=1/" in l), None)
    out["viva_first_audio_after_tap_ms"] = int((ts(first_chunk) - ts(tap_line)) * 1000) if tap_line and first_chunk else None
    out["viva_item1_ready_after_tap_ms"] = int((ts(item1) - ts(tap_line)) * 1000) if tap_line and item1 else None
    m = re.search(r"viva\.set n=(\d+) types=(\S+)", text)
    out["viva_set"] = {"n": int(m.group(1)) if m else None, "types": m.group(2) if m else None}
    # Answer the six items: "A" for the objective ones, a short answer otherwise.
    for k in range(1, 7):
        text = dev.wait(rf"viva\.item k={k}/", 90)
        dev.wait(r"SMOKE state \w+->FOLLOW_UP", 90)
        typ = re.findall(rf"viva\.item k={k}/\d+ type=(\w+)", text)
        dev.dbg("inject", "A" if typ and typ[-1] == "mcq" else "Pata nahi")
        dev.wait(rf"viva\.grade k={k} ", 60)
    text = dev.wait(r"viva\.score score=\d+ total=\d+ named=(true|false)", 120)
    text = dev.wait(r"SMOKE state SPEAKING->IDLE", 60); dev.keep(text)
    m = re.search(r"viva\.score score=(\d+) total=(\d+) named=(true|false)", text)
    out["viva_score"] = {"score": int(m.group(1)), "total": int(m.group(2)), "named": m.group(3) == "true"} if m else None
    name_lines = [l for t in dev.all_log for l in t.splitlines() if NAME in l]
    out["name_log_lines"] = len(name_lines)
    out["viva_pass"] = bool(out["viva_set"]["n"] == 6 and out["viva_score"] and out["viva_score"]["named"] and not name_lines
                            and (out["viva_first_audio_after_tap_ms"] or 9e9) <= 1500)

    if args.only == "viva":
        return finish(out, args)
    return lesson_only(dev, out, args)


def lesson_only(dev, out, args) -> int:
    if args.only not in ("", "lesson"):
        return finish(out, args)
    # 3. Hinglish Electricity lesson with a doubt.
    dev.dbg("new_session"); time.sleep(3); dev.clear()
    dev.dbg("inject", "Class 10 Science Electricity padhao")
    text = dev.wait(r"lesson\.segment k=1 ", 30)
    time.sleep(8)
    dev.dbg("mic"); time.sleep(0.6); dev.dbg("mic")  # barge-in: stop listening at once
    dev.wait(r"lesson\.bargein k=1", 10)
    time.sleep(3)
    dev.dbg("inject", "Electric current ki SI unit kya hai?")
    text = dev.wait(r"lesson\.doubt k=1 scope=", 120)
    dev.wait(r"SMOKE state \w+->FOLLOW_UP", 120)
    dev.dbg("inject", "aage")
    text = dev.wait(r"lesson\.gap k=1 ms=\d+", 30); dev.keep(text)
    gap1 = re.search(r"lesson\.gap k=1 ms=(\d+)", text)
    resumed = re.search(r"lesson\.resume k=1 sentence=(\d+)", text)
    dev.clear()
    dev.wait(r"SMOKE state \w+->FOLLOW_UP", 300)
    dev.dbg("lesson_action", "CONTINUE")
    text = dev.wait(r"lesson\.gap k=2 ms=\d+", 30); dev.keep(text)
    gap2 = re.search(r"lesson\.gap k=2 ms=(\d+)", text)
    doubt = re.search(r"lesson\.doubt k=1 scope=(\w+)", text) or re.search(r"lesson\.doubt k=1 scope=(\w+)", "\n".join(dev.all_log))
    dev.dbg("lesson_action", "END"); time.sleep(3)
    plan = re.search(r"lesson\.plan chapter=\S+ n=(\d+) .*script=(\w+)", "\n".join(dev.all_log))
    out["lesson"] = {
        "plan_parts": int(plan.group(1)) if plan else None, "script": plan.group(2) if plan else None,
        "doubt_scope": doubt.group(1) if doubt else None, "resumed_at_sentence": int(resumed.group(1)) if resumed else None,
        "gap_after_aage_ms": int(gap1.group(1)) if gap1 else None, "gap_part2_ms": int(gap2.group(1)) if gap2 else None,
    }
    out["lesson"]["pass"] = bool(gap1 and int(gap1.group(1)) <= 1000 and gap2 and int(gap2.group(1)) <= 1000 and resumed and doubt)
    return finish(out, args)


def finish(out, args) -> int:
    stamp = time.strftime("%Y%m%d-%H%M%S")
    path = ROOT / "artifacts" / f"demo-gate-{args.serial}-{stamp}.json"
    path.write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(out, ensure_ascii=False, indent=1))
    print(f"Report: {path.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
