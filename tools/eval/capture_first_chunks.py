#!/usr/bin/env python3
"""Owner veto clips for A1 (PM rule V-3): 10 eval answers whose first chunk was cut early,
synthesised by the device's own TTS exactly as the app queues them (first chunk, then whole
sentences), next to the same answer spoken as whole sentences. Writes
artifacts/a1-audio/<id>-a1.wav and <id>-whole.wav plus an index.md. Nothing is spoken aloud.

Usage:  python3 -I tools/eval/capture_first_chunks.py --serial emulator-5580 [--eval artifacts/eval-….json]
"""
import argparse
import glob
import json
import os
import re
import shlex
import subprocess
import time
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PKG = "com.vaniguru.app"
RECEIVER = f"{PKG}/.debug.DebugCommandReceiver"


def adb_path() -> str:
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else "adb")


def adb(serial, *args):
    return subprocess.run([adb_path(), "-s", serial, *args], capture_output=True, text=True).stdout


def sentences(text: str) -> list[str]:
    parts = re.split(r"(?<=[.?!।])\s+", text.strip())
    return [p for p in parts if p.strip()]


def synth(serial: str, pieces: list[str], lang: str, tag: str, out: Path) -> bool:
    remote = f"/data/user/0/{PKG}/files/debug/tts-{tag}"
    adb(serial, "shell", f"run-as {PKG} rm -rf files/debug/tts-{tag}")
    adb(serial, "logcat", "-c")
    arg = "||".join(pieces)
    adb(serial, "shell", f"am broadcast -n {RECEIVER} --es cmd tts_file --es arg {shlex.quote(arg)} --es out {remote} --es lang {lang}")
    for _ in range(80):
        if "SMOKE tts.file n=" in adb(serial, "logcat", "-d", "-v", "time", "VaniGuru:D", "*:S"):
            break
        time.sleep(0.5)
    else:
        return False
    frames, params = b"", None
    for i in range(len(pieces)):
        data = subprocess.run([adb_path(), "-s", serial, "exec-out", "run-as", PKG, "cat", f"files/debug/tts-{tag}/piece-{i}.wav"],
                              capture_output=True).stdout
        tmp = out.with_suffix(f".p{i}.wav")
        tmp.write_bytes(data)
        try:
            with wave.open(str(tmp)) as w:
                params = params or w.getparams()
                frames += w.readframes(w.getnframes())
        except wave.Error:
            pass
        tmp.unlink(missing_ok=True)
    if not params:
        return False
    with wave.open(str(out), "wb") as w:
        w.setparams(params)
        w.writeframes(frames)
    return True


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--serial", default="emulator-5580")
    p.add_argument("--eval", default="")
    args = p.parse_args()
    if args.serial == "emulator-5554":
        raise SystemExit("emulator-5554 is the owner's: never used")
    path = args.eval or sorted(glob.glob(str(ROOT / "artifacts" / "eval-*.json")))[-1]
    results = json.loads(Path(path).read_text())["results"]
    early = [r for r in results if r.get("first_chunk_reason") in ("clause", "cap") and r.get("first_chunk_text")][:10]
    out_dir = ROOT / "artifacts" / "a1-audio"
    out_dir.mkdir(parents=True, exist_ok=True)
    index = ["# A1 first-chunk clips for owner veto (PM rule V-3)", "", f"From `{Path(path).name}`. `-a1.wav` is what the app now does "
             "(first chunk as its own utterance); `-whole.wav` is the old whole-sentence delivery of the same text.", ""]
    for r in early:
        answer = r["answer"]
        chunk = r["first_chunk_text"].strip()
        rest = answer[len(chunk):].strip() if answer.startswith(chunk) else answer
        lang = "hi-IN" if not re.fullmatch(r"[\x00-\x7F]+", answer) or r["id"].find("-en-") < 0 else "en-IN"
        if "-en-" in r["id"]:
            lang = "en-IN"
        a1 = [chunk] + sentences(rest)
        whole = sentences(answer)
        ok1 = synth(args.serial, a1, lang, r["id"] + "-a1", out_dir / f"{r['id']}-a1.wav")
        ok2 = synth(args.serial, whole, lang, r["id"] + "-whole", out_dir / f"{r['id']}-whole.wav")
        index.append(f"- **{r['id']}** ({r['first_chunk_reason']}, {r['first_chunk_words']} words): \"{chunk}\" | rest: \"{rest[:90]}…\" "
                     f"— a1={'ok' if ok1 else 'failed'} whole={'ok' if ok2 else 'failed'}")
        print(index[-1], flush=True)
    (out_dir / "index.md").write_text("\n".join(index) + "\n", encoding="utf-8")
    print(f"Clips: {out_dir.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
