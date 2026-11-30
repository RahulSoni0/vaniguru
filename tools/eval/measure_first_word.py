#!/usr/bin/env python3
"""First-word timing on a device (docs/REVAMP_SPEC.md §00.9): six textbook questions, each in a
fresh session, then a three-question chain in one session.

Per question it reads the markers of that turn: turn.first_audio (transcript accepted → first TTS
chunk starts; the number the owner hears), gen.prep, gen.first, gen.first_sentence, the prompt
size (llm.prompt) and device.thermal. Prints a table and the medians; writes
artifacts/first-word-<stamp>.json. Nothing on the phone is changed (no volume, no Airplane Mode).

Usage:  python3 -I tools/eval/measure_first_word.py --serial <device-serial> [--label E0]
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
RECEIVER = "com.vaniguru.app/.debug.DebugCommandReceiver"
SINGLE = [
    "Class 9 Science, sound wave ki frequency aur pitch ka kya rishta hai?",
    "Photosynthesis mein kaunsi gas nikalti hai?",
    "Newton ka pehla niyam kya hai?",
    "Mitochondria ko cell ka powerhouse kyun kehte hain?",
    "Bharat ka samvidhan kab lagu hua?",
    "Sound ki speed hawa mein kitni hoti hai?",
]
CHAIN = [
    "Sound kya hoti hai?",
    "Iski speed kitni hoti hai?",
    "Aur yeh vacuum mein kyun nahi chalti?",
]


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
        return self.adb("logcat", "-d", "-v", "time", "VaniGuru:D", "LiteRtLlmEngine:D", "*:S")


def turn(dev: Device, text: str, timeout: float) -> dict:
    dev.adb("logcat", "-c")
    dev.dbg("inject", text)
    start = time.time()
    joined = ""
    while time.time() - start < timeout:
        joined = dev.log()
        if re.search(r"SMOKE state SPEAKING->(IDLE|FOLLOW_UP)", joined) and "SMOKE answer.text" in joined:
            break
        time.sleep(0.5)

    def first(pattern: str):
        m = re.search(pattern, joined)
        return int(m.group(1)) if m else None

    prompt = re.search(r"SMOKE llm\.prompt kind=(\w+) chars=(\d+) instr=(\d+) passage=(\d+) grounded=(\d+) chain=(\d+)", joined)
    answer = re.search(r'SMOKE answer\.text text="(.*?)" sources=', joined)
    return {
        "q": text,
        "first_audio_ms": first(r"SMOKE turn\.first_audio ms=(\d+)"),
        "gen_prep_ms": first(r"gen\.prep ms=(\d+)"),
        "gen_first_ms": first(r"gen\.first ms=(\d+)"),
        "first_sentence_ms": first(r"SMOKE gen\.first_sentence ms=(\d+)"),
        "thermal": first(r"SMOKE device\.thermal status=(\d+)"),
        # docs/VOICE_PLAN.md A1/A2/A7 markers.
        "first_chunk_ms": first(r"SMOKE tts\.first_chunk words=\d+ reason=\w+ ms=(\d+)"),
        "first_chunk_words": first(r"SMOKE tts\.first_chunk words=(\d+)"),
        "first_chunk_reason": (re.search(r"SMOKE tts\.first_chunk words=\d+ reason=(\w+)", joined) or [None, None])[1],
        "clone_ms": first(r"gen\.clone ms=(\d+)"),
        "clone_fresh": first(r"gen\.clone ms=\d+ base=\d+c fresh=(\d)"),
        "turn_tokens": first(r"SMOKE llm\.prompt kind=\w+ .* turn_tok=(\d+)"),
        "cache_hit": first(r"SMOKE answer\.cache hit=(\d)"),
        "kind": prompt.group(1) if prompt else None,
        "chars": int(prompt.group(2)) if prompt else None,
        "passage": int(prompt.group(4)) if prompt else None,
        "grounded": int(prompt.group(5)) if prompt else None,
        "chain": int(prompt.group(6)) if prompt else None,
        "answer": answer.group(1) if answer else "",
        "ends_with_question": bool(answer and answer.group(1).rstrip().endswith(("?", "؟"))),
    }


def median(values):
    values = sorted(v for v in values if v is not None)
    return values[len(values) // 2] if values else None


def set_flags(dev: "Device", flags: str) -> None:
    for item in filter(None, flags.split(",")):
        name, _, value = item.partition("=")
        dev.dbg("flag", f"{name} {value or 'on'}")
    time.sleep(0.5)


def run_ab(args) -> int:
    """Each question is asked once per flag set, the sets alternating, so phone drift (thermal,
    memory pressure) hits every set alike. The chain is asked once per set."""
    if args.serial == "emulator-5554":
        raise SystemExit("emulator-5554 is the owner's: never used")
    dev = Device(args.serial)
    sets = args.ab.split("|")
    dev.dbg("session", "lang=HINGLISH role=STUDENT")
    time.sleep(4)
    rows = []
    for i, q in enumerate(SINGLE):
        order = sets if i % 2 == 0 else list(reversed(sets))
        for flags in order:
            set_flags(dev, flags)
            dev.dbg("new_session")
            time.sleep(2.5)
            r = {"set": "single", "flags": flags, **turn(dev, q, args.timeout)}
            rows.append(r)
            print(f"[{flags:>22}] single first_audio={r['first_audio_ms']} gen.first={r['gen_first_ms']} chunk={r['first_chunk_ms']}/{r['first_chunk_words']}w "
                  f"sentence={r['first_sentence_ms']} chars={r['chars']} thermal={r['thermal']}  {q[:40]}", flush=True)
    for flags in sets:
        set_flags(dev, flags)
        dev.dbg("new_session")
        time.sleep(2.5)
        for q in CHAIN:
            r = {"set": "chain", "flags": flags, **turn(dev, q, args.timeout)}
            rows.append(r)
            print(f"[{flags:>22}] chain  first_audio={r['first_audio_ms']} gen.first={r['gen_first_ms']} chunk={r['first_chunk_ms']}/{r['first_chunk_words']}w "
                  f"chars={r['chars']} thermal={r['thermal']}  {q[:40]}", flush=True)
    summary = {"label": args.label, "sets": {}}
    for flags in sets:
        mine = [r for r in rows if r["flags"] == flags]
        single = [r for r in mine if r["set"] == "single"]
        chained = [r for r in mine if r["set"] == "chain"][1:]
        summary["sets"][flags] = {
            "single_median_first_audio_ms": median(r["first_audio_ms"] for r in single),
            "chain_median_first_audio_ms": median(r["first_audio_ms"] for r in chained),
            "all9_median_first_audio_ms": median(r["first_audio_ms"] for r in mine),
            "median_gen_first_ms": median(r["gen_first_ms"] for r in mine),
            "median_first_chunk_ms": median(r["first_chunk_ms"] for r in mine),
            "median_first_sentence_ms": median(r["first_sentence_ms"] for r in mine),
            "median_prompt_chars": median(r["chars"] for r in mine),
            "answers_ending_with_question": sum(r["ends_with_question"] for r in mine),
        }
    summary["max_thermal"] = max((r["thermal"] or 0) for r in rows)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = ROOT / "artifacts" / f"first-word-ab-{args.serial}-{stamp}.json"
    out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(summary, indent=1))
    print(f"Report: {out.relative_to(ROOT)}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--serial", required=True)
    parser.add_argument("--label", default="")
    parser.add_argument("--timeout", type=float, default=90)
    parser.add_argument("--flags", default="", help="comma list for `dbg flag`, e.g. a1=off,a2=off (RAM only)")
    parser.add_argument("--ab", default="", help="A/B: flag sets split by '|', alternated per question to cancel drift")
    args = parser.parse_args()
    if args.ab:
        return run_ab(args)
    if args.serial == "emulator-5554":
        raise SystemExit("emulator-5554 is the owner's: never used")
    dev = Device(args.serial)
    for item in filter(None, args.flags.split(",")):
        name, _, value = item.partition("=")
        dev.dbg("flag", f"{name} {value or 'on'}")
    dev.dbg("session", "lang=HINGLISH role=STUDENT")
    time.sleep(4)
    rows = []
    for q in SINGLE:
        dev.dbg("new_session")
        time.sleep(2.5)
        rows.append({"set": "single", **turn(dev, q, args.timeout)})
        r = rows[-1]
        print(f"single first_audio={r['first_audio_ms']} gen.first={r['gen_first_ms']} prep={r['gen_prep_ms']} chunk={r['first_chunk_ms']}/{r['first_chunk_words']}w clone={r['clone_ms']} "
              f"sentence={r['first_sentence_ms']} chars={r['chars']} thermal={r['thermal']}  {q[:50]}", flush=True)
        time.sleep(1)
    dev.dbg("new_session")
    time.sleep(2.5)
    for q in CHAIN:
        rows.append({"set": "chain", **turn(dev, q, args.timeout)})
        r = rows[-1]
        print(f"chain  first_audio={r['first_audio_ms']} gen.first={r['gen_first_ms']} prep={r['gen_prep_ms']} chunk={r['first_chunk_ms']}/{r['first_chunk_words']}w clone={r['clone_ms']} "
              f"sentence={r['first_sentence_ms']} chars={r['chars']} chainChars={r['chain']} thermal={r['thermal']}  {q[:50]}", flush=True)
        time.sleep(1)
    single = [r for r in rows if r["set"] == "single"]
    chained = [r for r in rows if r["set"] == "chain"][1:]
    summary = {
        "label": args.label,
        "single_median_first_audio_ms": median(r["first_audio_ms"] for r in single),
        "single_median_gen_first_ms": median(r["gen_first_ms"] for r in single),
        "single_median_gen_prep_ms": median(r["gen_prep_ms"] for r in single),
        "single_median_first_sentence_ms": median(r["first_sentence_ms"] for r in single),
        "single_median_prompt_chars": median(r["chars"] for r in single),
        "chain_median_first_audio_ms": median(r["first_audio_ms"] for r in chained),
        "chain_median_gen_first_ms": median(r["gen_first_ms"] for r in chained),
        "all9_median_first_audio_ms": median(r["first_audio_ms"] for r in rows),
        "single_median_first_chunk_ms": median(r["first_chunk_ms"] for r in single),
        "median_clone_ms": median(r["clone_ms"] for r in rows),
        "median_turn_tokens": median(r["turn_tokens"] for r in rows),
        "first_chunk_words": [r["first_chunk_words"] for r in rows],
        "first_chunk_reasons": [r["first_chunk_reason"] for r in rows],
        "flags": args.flags,
        "answers_ending_with_question": sum(r["ends_with_question"] for r in rows),
        "max_thermal": max((r["thermal"] or 0) for r in rows),
    }
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = ROOT / "artifacts" / f"first-word-{args.serial}-{stamp}.json"
    out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(summary, indent=1))
    print(f"Report: {out.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
