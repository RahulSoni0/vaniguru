#!/usr/bin/env python3
"""C4 soak (docs/VOICE_PLAN.md C4): a long session without leaks.

For --minutes (default 30) it alternates a guided Electricity lesson (parts continued by the
`lesson_action CONTINUE` button) with injected questions (50 over the run), all in one session,
and samples `dbg mem` (PSS, threads, fds) every 60 s. Counts trim.memory markers, native errors
(gen.failed, FATAL) and low-memory kills of the app. Gates: PSS slope <= 50 MB over the run,
threads and fds flat (+-5), 0 native errors, 0 kills. Writes artifacts/soak-<serial>-<stamp>.json.
Nothing on the phone is changed (no volume, no Airplane Mode).

Usage:  python3 -I tools/eval/soak.py --serial emulator-5580 [--minutes 30]
"""
import argparse
import json
import os
import re
import shlex
import subprocess
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PKG = "com.vaniguru.app"
RECEIVER = f"{PKG}/.debug.DebugCommandReceiver"
QUESTIONS = [
    "Ohm ka niyam kya hai?", "Resistance ki SI unit kya hai?", "Electric power kise kehte hain?",
    "Photosynthesis mein kaunsi gas nikalti hai?", "Sound ki speed hawa mein kitni hoti hai?",
    "Newton ka pehla niyam kya hai?", "Bharat ka samvidhan kab lagu hua?", "Mitochondria ko powerhouse kyun kehte hain?",
    "Fuse wire kaise kaam karta hai?", "Series aur parallel circuit mein kya fark hai?",
]


def adb_path() -> str:
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else "adb")


class Dev:
    def __init__(self, serial):
        self.serial = serial

    def adb(self, *args):
        return subprocess.run([adb_path(), "-s", self.serial, *args], capture_output=True, text=True).stdout

    def dbg(self, cmd, arg=""):
        self.adb("shell", f"am broadcast -n {RECEIVER} --es cmd {cmd} --es arg {shlex.quote(arg)}")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--serial", required=True)
    p.add_argument("--minutes", type=float, default=30)
    args = p.parse_args()
    if args.serial == "emulator-5554":
        raise SystemExit("emulator-5554 is the owner's: never used")
    dev = Dev(args.serial)
    dev.adb("logcat", "-c")
    log_path = ROOT / "artifacts" / f"soak-{args.serial}-{time.strftime('%Y%m%d-%H%M%S')}.log"
    logcat = subprocess.Popen([adb_path(), "-s", args.serial, "logcat", "-v", "time", "-b", "main,events",
                               "VaniGuru:D", "LiteRtLlmEngine:D", "AndroidRuntime:E", "am_kill:I", "*:S"],
                              stdout=open(log_path, "w"), stderr=subprocess.DEVNULL)
    samples = []
    asked = 0
    lessons = 0
    end = time.time() + args.minutes * 60
    next_sample = 0.0
    phase = 0
    try:
        while time.time() < end:
            if time.time() >= next_sample:
                dev.dbg("mem")
                time.sleep(1.5)
                text = log_path.read_text(errors="ignore")
                m = re.findall(r"mem\.pss kb=(\d+) .*threads=(-?\d+) fds=(-?\d+)", text)
                if m:
                    kb, th, fd = m[-1]
                    samples.append({"t_s": round(args.minutes * 60 - (end - time.time())), "pss_kb": int(kb), "threads": int(th), "fds": int(fd)})
                    print(f"t={samples[-1]['t_s']}s pss={int(kb)//1024}MB threads={th} fds={fd} asked={asked} lessons={lessons}", flush=True)
                next_sample = time.time() + 60
            if phase % 3 == 0:
                # Two lesson parts, then leave the lesson.
                dev.dbg("lesson", "Class 10 Science Electricity padhao")
                lessons += 1
                time.sleep(40)
                dev.dbg("lesson_action", "CONTINUE")
                time.sleep(35)
                dev.dbg("lesson_action", "END")
                time.sleep(5)
            else:
                for _ in range(3):
                    dev.dbg("inject", QUESTIONS[asked % len(QUESTIONS)])
                    asked += 1
                    time.sleep(22)
            phase += 1
    finally:
        time.sleep(3)
        logcat.terminate()
    text = log_path.read_text(errors="ignore")
    trims = len(re.findall(r"SMOKE trim\.memory", text))
    native = len(re.findall(r"gen\.failed|FATAL EXCEPTION|SIGSEGV", text))
    kills = len(re.findall(r"am_kill.*com\.vaniguru\.app", text))
    first, last = (samples[0], samples[-1]) if samples else ({}, {})
    # Slope from the post-warm-up minimum to the end, the leak signal.
    warm = samples[2:] if len(samples) > 4 else samples
    slope_mb = ((last.get("pss_kb", 0) - min(s["pss_kb"] for s in warm)) / 1024) if warm else None
    summary = {
        "serial": args.serial, "minutes": args.minutes, "questions": asked, "lessons": lessons, "samples": len(samples),
        "pss_start_mb": first.get("pss_kb", 0) // 1024, "pss_end_mb": last.get("pss_kb", 0) // 1024,
        "pss_growth_after_warmup_mb": round(slope_mb, 1) if slope_mb is not None else None,
        "threads_start": first.get("threads"), "threads_end": last.get("threads"),
        "fds_start": first.get("fds"), "fds_end": last.get("fds"),
        "trim_memory": trims, "native_errors": native, "kills": kills,
    }
    summary["pass"] = bool(samples) and (slope_mb or 0) <= 50 and abs((last.get("threads") or 0) - (first.get("threads") or 0)) <= 5 \
        and abs((last.get("fds") or 0) - (first.get("fds") or 0)) <= 5 and native == 0 and kills == 0
    out = log_path.with_suffix(".json")
    out.write_text(json.dumps({"summary": summary, "samples": samples}, indent=1), encoding="utf-8")
    print(json.dumps(summary, indent=1))
    print(f"Report: {out.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
