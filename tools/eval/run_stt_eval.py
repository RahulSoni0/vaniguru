#!/usr/bin/env python3
"""Speech-recognition eval on the emulator: Sherpa-ONNX (Silero VAD + IndicConformer).

For every line of stt_clips.jsonl it synthesises the sentence with a macOS voice (`say`),
converts it to 16 kHz mono WAV, pushes it into the app sandbox, runs it through the app's real
Sherpa path with the debug `sherpa` command (docs/KRD.md §12), and scores the transcript by
character error rate (CER) after light normalisation. Writes artifacts/stt-eval-<stamp>.md.

Synthetic voices are cleaner than children in a classroom, so these numbers are an upper bound
on accuracy; they catch regressions (a broken VAD, a wrong model, clipped onsets), not field WER.

Usage:  python3 tools/eval/run_stt_eval.py [--max-cer 0.25] [--serial emulator-5580]
"""
import argparse
import json
import re
import subprocess
import sys
import tempfile
import time
import unicodedata
from pathlib import Path

def _adb_path() -> str:
    """The SDK's adb (same one the shell scripts use); a second adb version restarts the server."""
    import os, shutil
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else (shutil.which("adb") or "adb"))


ROOT = Path(__file__).resolve().parents[2]
CLIPS = Path(__file__).with_name("stt_clips.jsonl")
PKG = "com.vaniguru.app"
RECEIVER = f"{PKG}/.debug.DebugCommandReceiver"


def adb(serial: str, *args: str) -> str:
    return subprocess.run([_adb_path(), "-s", serial, *args], capture_output=True, text=True).stdout


def normalise(text: str) -> str:
    text = unicodedata.normalize("NFC", text.lower())
    text = re.sub(r"[^\w\s]", " ", text)
    return re.sub(r"\s+", "", text)  # CER ignores word boundaries: ASR splits compounds freely


def cer(ref: str, hyp: str) -> float:
    r, h = normalise(ref), normalise(hyp)
    if not r:
        return 0.0 if not h else 1.0
    prev = list(range(len(h) + 1))
    for i, rc in enumerate(r, 1):
        cur = [i] + [0] * len(h)
        for j, hc in enumerate(h, 1):
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (rc != hc))
        prev = cur
    return prev[-1] / len(r)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--serial", default="emulator-5580")
    parser.add_argument("--max-cer", type=float, default=0.25, help="gate on mean CER")
    args = parser.parse_args()

    items = [json.loads(l) for l in CLIPS.read_text(encoding="utf-8").splitlines() if l.strip()]
    if args.serial.startswith("emulator-"):  # never change a real phone's volume
        adb(args.serial, "shell", "cmd", "media_session", "volume", "--stream", "3", "--set", "0")
    rows, scores = [], []
    with tempfile.TemporaryDirectory() as tmp:
        for item in items:
            aiff, wav = Path(tmp, f"{item['id']}.aiff"), Path(tmp, f"{item['id']}.wav")
            subprocess.run(["/usr/bin/say", "-v", item["voice"], "-o", str(aiff), item["text"]], check=True)
            subprocess.run(["afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1", str(aiff), str(wav)], check=True)
            device_tmp = f"/data/local/tmp/vg_{item['id']}.wav"
            adb(args.serial, "push", str(wav), device_tmp)
            adb(args.serial, "shell", f"cat {device_tmp} | run-as {PKG} sh -c 'mkdir -p files/debug && cat > files/debug/stt.wav'")
            adb(args.serial, "shell", f"rm -f {device_tmp}")
            # Teacher→Student drops any pending question, so the injected transcript is harmless.
            for cmd, arg in (("mode", "TEACHER"), ("mode", "STUDENT")):
                adb(args.serial, "shell", f"am broadcast -n {RECEIVER} --es cmd {cmd} --es arg {arg}")
            adb(args.serial, "logcat", "-c")
            adb(args.serial, "shell", f"am broadcast -n {RECEIVER} --es cmd sherpa --es arg /data/user/0/{PKG}/files/debug/stt.wav --es lang {item['lang']}")
            hyp, ms = None, None
            for _ in range(60):
                log = adb(args.serial, "logcat", "-d", "-s", "VaniGuru:D", "SherpaOnnxSttEngine:D")
                m = re.search(r'SMOKE stt\.sherpa text="(.*?)"', log)
                if m or "stt.sherpa.failed" in log:
                    hyp = m.group(1) if m else ""
                    t = re.search(r"sherpa\.transcript .* ms=(\d+)", log)
                    ms = int(t.group(1)) if t else None
                    break
                time.sleep(0.5)
            score = cer(item["text"], hyp or "")
            scores.append(score)
            rows.append((item["id"], item["lang"], score, ms, item["text"], hyp))
            print(f"{item['id']:<14} {item['lang']:<6} CER {score:5.2f}  {ms or '-':>5} ms  ref: {item['text']}  hyp: {hyp}", flush=True)

    mean = sum(scores) / max(len(scores), 1)
    by_lang = {}
    for _, lang, s, *_ in rows:
        by_lang.setdefault(lang, []).append(s)
    summary = {"clips": len(rows), "mean_cer": round(mean, 3),
               "by_language": {k: round(sum(v) / len(v), 3) for k, v in by_lang.items()}}
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = ROOT / "artifacts" / f"stt-eval-{stamp}.md"
    out.parent.mkdir(exist_ok=True)
    out.write_text("# STT eval\n\n```\n" + json.dumps(summary, ensure_ascii=False, indent=1) + "\n```\n\n| id | lang | CER | ms | reference | transcript |\n|---|---|---|---|---|---|\n" +
                   "\n".join(f"| {i} | {l} | {s:.2f} | {m or ''} | {r} | {h} |" for i, l, s, m, r, h in rows) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=1))
    print(f"Report: {out.relative_to(ROOT)}")
    return 0 if mean <= args.max_cer else 1


if __name__ == "__main__":
    sys.exit(main())
