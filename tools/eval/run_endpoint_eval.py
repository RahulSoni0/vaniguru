#!/usr/bin/env python3
"""Slow-speaker check for the VAD end-of-speech (docs/VOICE_PLAN.md A3).

Eight questions are spoken in pieces by a macOS voice (`say`), with 0.4-0.7 s pauses inside them
(the mid-question pauses children make) and 1.5 s of silence at the end. Each clip is pushed into
the app sandbox and run through the real capture endpointer (Silero VAD, 50 ms frames) with the
debug `endpoint` command. A clip is truncated when the endpoint fires before its last speech.
Keep rule: 0 of 8 truncated at the wait under test. Writes artifacts/endpoint-eval-<stamp>.json.
No download; nothing on the phone is changed.

Usage:  python3 -I tools/eval/run_endpoint_eval.py --serial emulator-5580 [--wait-ms 800]
"""
import argparse
import json
import os
import re
import struct
import subprocess
import tempfile
import time
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PKG = "com.vaniguru.app"
RECEIVER = f"{PKG}/.debug.DebugCommandReceiver"
RATE = 16_000

# (voice, pieces, pause ms between pieces)
CLIPS = [
    ("Lekha", ["सर, ओम का नियम", "क्या होता है?"], 600),
    ("Lekha", ["फोटोसिंथेसिस में", "कौन सी गैस", "निकलती है?"], 500),
    ("Rishi", ["Sir, what is", "the unit of", "electric current?"], 700),
    ("Rishi", ["Why does the sky", "look blue?"], 450),
    ("Lekha", ["ध्वनि की गति", "हवा में", "कितनी होती है?"], 650),
    ("Rishi", ["Newton's first law", "means what?"], 400),
    ("Lekha", ["माइटोकॉन्ड्रिया को", "पावरहाउस क्यों कहते हैं?"], 700),
    ("Rishi", ["How does a fuse", "protect", "our appliances?"], 550),
]


def adb_path() -> str:
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else "adb")


def adb(serial, *args):
    return subprocess.run([adb_path(), "-s", serial, *args], capture_output=True, text=True).stdout


def piece_pcm(text: str, voice: str, tmp: Path, n: int) -> bytes:
    aiff = tmp / f"p{n}.aiff"
    wav = tmp / f"p{n}.wav"
    voices = subprocess.run(["say", "-v", "?"], capture_output=True, text=True).stdout
    args = ["say", "-o", str(aiff)] + (["-v", voice] if voice in voices else []) + [text]
    subprocess.run(args, check=True)
    subprocess.run(["afconvert", "-f", "WAVE", "-d", f"LEI16@{RATE}", "-c", "1", str(aiff), str(wav)], check=True)
    with wave.open(str(wav)) as w:
        return w.readframes(w.getnframes())


def build(clip, tmp: Path, index: int) -> Path:
    voice, pieces, pause = clip
    silence = lambda ms: b"\x00\x00" * (RATE * ms // 1000)
    pcm = silence(300)
    for i, text in enumerate(pieces):
        if i:
            pcm += silence(pause)
        pcm += piece_pcm(text, voice, tmp, index * 10 + i)
    pcm += silence(1500)
    out = tmp / f"slow{index}.wav"
    with wave.open(str(out), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(pcm)
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--serial", default="emulator-5580")
    parser.add_argument("--wait-ms", type=int, default=800)
    args = parser.parse_args()
    if args.serial == "emulator-5554":
        raise SystemExit("emulator-5554 is the owner's: never used")
    rows = []
    with tempfile.TemporaryDirectory() as d:
        tmp = Path(d)
        adb(args.serial, "shell", "run-as", PKG, "mkdir", "-p", "files/debug")
        for i, clip in enumerate(CLIPS):
            wav = build(clip, tmp, i)
            remote_tmp = f"/data/local/tmp/slow{i}.wav"
            adb(args.serial, "push", str(wav), remote_tmp)
            target = f"/data/user/0/{PKG}/files/debug/slow{i}.wav"
            adb(args.serial, "shell", f"run-as {PKG} cp {remote_tmp} files/debug/slow{i}.wav")
            adb(args.serial, "logcat", "-c")
            adb(args.serial, "shell", f"am broadcast -n {RECEIVER} --es cmd endpoint --es arg {target} --es ms {args.wait_ms}")
            line = ""
            for _ in range(60):
                log = adb(args.serial, "logcat", "-d", "-v", "time", "VaniGuru:D", "*:S")
                m = re.search(r"SMOKE stt\.endpoint_sim end_ms=(-?\d+) last_speech_ms=(-?\d+) truncated=(\d)", log)
                if m:
                    line = m.group(0)
                    break
                time.sleep(0.5)
            m = re.search(r"end_ms=(-?\d+) last_speech_ms=(-?\d+) truncated=(\d)", line)
            row = {
                "clip": " … ".join(clip[1]), "pause_ms": clip[2],
                "end_ms": int(m.group(1)) if m else None,
                "last_speech_ms": int(m.group(2)) if m else None,
                "truncated": (m.group(3) == "1") if m else None,
            }
            row["lag_ms"] = (row["end_ms"] - row["last_speech_ms"]) if m and row["end_ms"] >= 0 else None
            rows.append(row)
            print(json.dumps(row, ensure_ascii=False), flush=True)
    truncated = sum(1 for r in rows if r["truncated"])
    lags = sorted(r["lag_ms"] for r in rows if r["lag_ms"] is not None)
    summary = {
        "serial": args.serial, "wait_ms": args.wait_ms, "clips": len(rows), "truncated": truncated,
        "median_endpoint_lag_ms": lags[len(lags) // 2] if lags else None,
        "keep": truncated == 0,
    }
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = ROOT / "artifacts" / f"endpoint-eval-{args.serial}-{args.wait_ms}-{stamp}.json"
    out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(summary, indent=1))
    print(f"Report: {out.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
