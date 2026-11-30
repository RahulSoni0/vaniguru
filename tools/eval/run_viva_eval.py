#!/usr/bin/env python3
"""Viva eval (docs/REVAMP_SPEC.md §00.10.6): the generated chapter viva on six chapters.

For each chapter it walks the viva intake with debug commands (name skipped, then class, subject
and chapter by option id), waits for the questions and checks:
  n       viva.generated n >= 5 (gate: 5 of 6 chapters)
  qmark   every question ends with a question mark
  ground  each Q/A pair shares at least one content word (3+ letters, not a stop word) with that
          chapter's text in the pack (gate: >= 80% of all pairs)
and reports first_ms (question 1 parsed) and the whole generation time.

Needs a debug build (the `viva.pairs` marker) and a model on the device, and the NCERT pack on
the host for the grounding check (default ~/vaniguru-models/ncert/ncert_pack.db).

Usage:  python3 -I tools/eval/run_viva_eval.py [--serial emulator-5580] [--pack PATH]
"""
import argparse
import json
import os
import re
import shlex
import sqlite3
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PKG = "com.vaniguru.app"
RECEIVER = f"{PKG}/.debug.DebugCommandReceiver"
CHAPTERS = [
    (6, "Science", "Curiosity", 4),
    (8, "Science", "Science", 10),
    (9, "Science", "Exploration", 2),
    (10, "Science", "Science", 11),
    (10, "Social Science", "Democratic Politics", 1),
    (12, "Physics", "Physics Part-I", 1),
]
STOP = set("""the and for are was were with that this from into what which who whom whose when where why how
does did has have had its their there them they than then also only such over under about after before
kya hai hain hota hoti hote kaun kaise kitne kitna kitni kahan kab kis kise kisko ka ki ke ko se mein par aur
nahi ya jo yeh woh""".split())


def adb_path() -> str:
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else "adb")


class Device:
    def __init__(self, serial: str):
        self.serial = serial

    def adb(self, *args: str) -> str:
        return subprocess.run([adb_path(), "-s", self.serial, *args], capture_output=True, text=True).stdout

    def dbg(self, cmd: str, arg: str = "") -> None:
        self.adb("shell", f"am broadcast -n {RECEIVER} --es cmd {cmd} --es arg {shlex.quote(arg)}")

    def log(self) -> str:
        return self.adb("logcat", "-d", "-v", "time", "VaniGuru:D", "*:S")


def words(text: str) -> set:
    return {w for w in re.findall(r"[a-zA-Z]{3,}", text.lower()) if w not in STOP}


def wait(dev: Device, pattern: str, timeout: float) -> re.Match | None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        m = re.search(pattern, dev.log())
        if m:
            return m
        time.sleep(0.5)
    return None


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--serial", default="emulator-5580")
    parser.add_argument("--pack", default=os.path.expanduser("~/vaniguru-models/ncert/ncert_pack.db"))
    parser.add_argument("--timeout", type=float, default=240)
    args = parser.parse_args()
    db = sqlite3.connect(f"file:{args.pack}?mode=ro", uri=True)
    dev = Device(args.serial)
    dev.adb("logcat", "-c")
    dev.dbg("session", "lang=HINGLISH role=STUDENT")
    time.sleep(3)

    rows, grounded, pairs_total = [], 0, 0
    for grade, subject, book, chapter in CHAPTERS:
        text = " ".join(t for (t,) in db.execute(
            "SELECT text FROM chunks WHERE grade=? AND subject=? AND book=? AND chapter=?", (grade, subject, book, chapter)))
        vocab = words(text)
        dev.dbg("new_session")
        time.sleep(2)
        dev.adb("logcat", "-c")
        dev.dbg("viva")
        wait(dev, r"SMOKE viva\.intake step=name", 30)
        for option in ("name:skip", f"class:{grade}", f"subject:{subject}", f"chapter:{grade}|{subject}|{book}|{chapter}"):
            dev.dbg("viva_pick", option)
            time.sleep(1.5)
        gen = wait(dev, r"SMOKE viva\.generated n=(\d+) ms=(\d+) first_ms=(\d+)", args.timeout)
        pairs_m = re.search(r'SMOKE viva\.pairs text="(.*?)"', dev.log())
        pairs = [p.split(" || ", 1) for p in pairs_m.group(1).split(" ## ")] if pairs_m else []
        n = int(gen.group(1)) if gen else 0
        ok_q = all(q.strip().endswith(("?", "?")) for q, *_ in pairs) if pairs else False
        hits = sum(1 for q, *a in pairs if (words(q) | words(" ".join(a))) & vocab)
        grounded += hits
        pairs_total += len(pairs)
        row = {
            "chapter": f"Class {grade} {subject} · {book} Ch {chapter}",
            "n": n, "qmark": ok_q, "grounded": f"{hits}/{len(pairs)}",
            "ms": int(gen.group(2)) if gen else None, "first_ms": int(gen.group(3)) if gen else None,
            "pairs": pairs,
        }
        rows.append(row)
        print(f"{'PASS' if n >= 5 else 'FAIL'} {row['chapter']:<55} n={n} qmark={ok_q} grounded={row['grounded']} "
              f"first_ms={row['first_ms']} ms={row['ms']}", flush=True)
        dev.dbg("viva_cancel")
        time.sleep(2)

    five = sum(r["n"] >= 5 for r in rows)
    share = grounded / pairs_total if pairs_total else 0.0
    summary = {
        "chapters_with_5": f"{five}/{len(rows)}",
        "grounded_pairs": f"{grounded}/{pairs_total} ({share:.0%})",
        "all_question_marks": all(r["qmark"] for r in rows),
        "median_first_ms": sorted(r["first_ms"] for r in rows if r["first_ms"] is not None)[len(rows) // 2] if rows else None,
        "gate_n": five >= 5,
        "gate_ground": share >= 0.8,
    }
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = ROOT / "artifacts" / f"viva-eval-{stamp}.json"
    out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(summary, indent=1))
    print(f"Report: {out.relative_to(ROOT)}")
    return 0 if summary["gate_n"] and summary["gate_ground"] else 1


if __name__ == "__main__":
    sys.exit(main())
