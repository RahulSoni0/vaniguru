#!/usr/bin/env python3
"""Ask the app on the emulator every question in questions.jsonl and score the answers.

Drives the debug receiver (docs/KRD.md §8.5) and reads SMOKE markers from logcat, including
the debug-only `answer.text` marker with the full answer and its sources. No taps, no audio.

Per question it checks:
  route    the intent the orchestrator chose (ncert / general / curated / vague / out)
  cite     top retrieved citation matches the expected book (when one is expected)
  no_cite  a question the model should answer from its own knowledge shows NO NCERT source
  must     every group of alternatives has at least one hit in the answer (case-insensitive)
  must_not none of these words appear (catches answers that leak a previous topic)
  script   the answer is written in the expected script
  no_q_end (student answers, docs/REVAMP_SPEC.md §00.3) the answer does not end with a question
  chain    (items with "chain": "used"|"none") the question turn did, or did not, carry the
           session chain (`chain.context turns=`), docs/REVAMP_SPEC.md §0.8.6
and records time to the first token and the whole answer.

Every item starts a fresh session ("Naya session"), so one item's conversation never leaks into
the next; the item's own "setup" turns build the chain its question relies on.

The gated mean is over the core items; the per-language items ("set": "lang", §00.10.6) are
reported per language and feed the Languages.RELEASED gate (script check on at least 80%).
Timing (§00.9): medians of gen.prep, gen.first, gen.first_sentence, turn.first_audio and the
prompt size per prompt kind.

Writes artifacts/eval-<stamp>.json and .md, prints a summary, exits 1 below --min-score.

Usage:  python3 tools/eval/run_device_eval.py [--only ID ...] [--min-score 0.8] [--serial emulator-5580]
"""
import argparse
import json
import re
import shlex
import subprocess
import sys
import time
from pathlib import Path

def _adb_path() -> str:
    """The SDK's adb (same one the shell scripts use); a second adb version restarts the server."""
    import os, shutil
    env = os.environ.get("VANIGURU_ADB")
    sdk = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk")), "platform-tools", "adb")
    return env or (sdk if os.path.exists(sdk) else (shutil.which("adb") or "adb"))


ROOT = Path(__file__).resolve().parents[2]
QUESTIONS = Path(__file__).with_name("questions.jsonl")
PKG = "com.vaniguru.app"
RECEIVER = f"{PKG}/.debug.DebugCommandReceiver"
TAGS = ["VaniGuru:D", "LiteRtLlmEngine:D", "NcertPackStore:D", "AndroidRuntime:E", "*:S"]

INTENT_TO_ROUTE = {
    "GENERAL": "general",
    "VAGUE": "vague",
    "OUT_OF_SYLLABUS": "out",
    "TEACHER_PREP": "curated",
    "VIVA_START": "viva",
}


class Device:
    def __init__(self, serial: str):
        self.serial = serial

    def adb(self, *args: str, check: bool = True) -> str:
        out = subprocess.run([_adb_path(), "-s", self.serial, *args], capture_output=True, text=True)
        if check and out.returncode != 0:
            raise RuntimeError(out.stderr.strip())
        return out.stdout

    def dbg(self, cmd: str, arg: str = "") -> None:
        # One level of quoting: the device shell parses the command once. (Quoting twice delivered
        # every multi-word question wrapped in literal single quotes, so "Aur doosra?" ended in "'"
        # and no longer read as a question.)
        self.adb("shell", f"am broadcast -n {RECEIVER} --es cmd {cmd} --es arg {shlex.quote(arg)}")

    def uptime(self) -> float:
        """Seconds the device has been running; it stops while the host (and the emulator) sleeps."""
        try:
            return float(self.adb("shell", "cat /proc/uptime", check=False).split()[0])
        except (ValueError, IndexError):
            return 0.0

    def clear_log(self) -> None:
        self.adb("logcat", "-c")

    def log(self) -> list[str]:
        return self.adb("logcat", "-d", "-v", "time", *TAGS).splitlines()


def own_turn(lines: list[str], text: str) -> list[str]:
    """The lines from this question's own `heard text=` on: an answer of an earlier turn that lands
    late (after the log was cleared) is never taken for this one."""
    key = text.strip()[:30]
    for i in range(len(lines) - 1, -1, -1):
        if "SMOKE heard text=" in lines[i] and key in lines[i]:
            return lines[i:]
    return []


def wait_for_answer(dev: Device, timeout: float, text: str = "") -> tuple[list[str], float]:
    """Poll logcat until the turn ends (answer.text or a fallback). Returns lines and seconds."""
    start = time.time()
    while time.time() - start < timeout:
        lines = own_turn(dev.log(), text) if text else dev.log()
        joined = "\n".join(lines)
        if "SMOKE answer.text" in joined or re.search(r"SMOKE fallback kind=(VAGUE|OUT_OF_SYLLABUS|NOISE|LIVE)", joined):
            # Let the last log lines of the turn land.
            time.sleep(0.6)
            return (own_turn(dev.log(), text) if text else dev.log()), time.time() - start
        time.sleep(0.5)
    return (own_turn(dev.log(), text) if text else dev.log()), time.time() - start


# The emulator froze for longer than this while the item ran (the host slept): the item is re-asked.
HOST_PAUSE_S = 30


def ask(dev: Device, text: str, timeout: float, retries: int = 2) -> dict:
    device_before = dev.uptime()
    wall_before = time.time()
    dev.clear_log()
    dev.dbg("inject", text)
    lines, seconds = wait_for_answer(dev, timeout, text)
    paused = (time.time() - wall_before) - (dev.uptime() - device_before)
    if paused > HOST_PAUSE_S and retries > 0:
        # Not the app: the device clock stood still while the wall clock ran (laptop sleep).
        print(f"        host paused {paused:.0f}s during '{text[:40]}'; asking again", flush=True)
        result = ask(dev, text, timeout, retries - 1)
        result["host_pauses"] = result.get("host_pauses", 0) + 1
        return result
    joined = "\n".join(lines)
    intent = re.findall(r"SMOKE intent=([A-Z_]+) topic=(\S+)", joined)
    answers = re.findall(r'SMOKE answer\.text text="(.*?)" sources="(.*?)"', joined)
    rag = re.findall(r'SMOKE rag\.search hits=(\d+) top="(.*?)"', joined)
    first = re.findall(r"gen\.first ms=(\d+)", joined)
    prep = re.findall(r"gen\.prep ms=(\d+)", joined)
    first_sentence = re.findall(r"SMOKE gen\.first_sentence ms=(\d+)", joined)
    first_audio = re.findall(r"SMOKE turn\.first_audio ms=(\d+)", joined)
    prompts = re.findall(r"SMOKE llm\.prompt kind=(\w+) chars=(\d+) instr=(\d+) passage=(\d+) grounded=(\d+) chain=(\d+)", joined)
    fallback = re.findall(r"SMOKE fallback kind=([A-Z_]+)", joined)
    used = re.findall(r"SMOKE rag\.used source=([A-Z]+)", joined)
    relation = re.findall(r'SMOKE chain\.relation kind=([a-z_]+)', joined)
    context = re.findall(r"SMOKE chain\.context turns=(\d+) chars=(\d+)", joined)
    crash = "FATAL EXCEPTION" in joined and PKG in joined
    chunk = re.findall(r"SMOKE tts\.first_chunk words=(\d+) reason=(\w+) ms=(\d+)", joined)
    chunk_text = re.findall(r'SMOKE tts\.first_chunk\.text text="(.*?)"', joined)
    cache = re.findall(r"SMOKE answer\.cache hit=(\d)", joined)
    answer, sources = (answers[-1] if answers else ("", ""))
    return {
        "intents": [f"{i}:{t}" for i, t in intent],
        "answer": answer,
        "sources": [s for s in sources.split(" | ") if s],
        "rag": [{"hits": int(h), "top": t} for h, t in rag],
        "first_token_ms": int(first[-1]) if first else None,
        "prep_ms": int(prep[-1]) if prep else None,
        "first_sentence_ms": int(first_sentence[0]) if first_sentence else None,
        "first_audio_ms": int(first_audio[0]) if first_audio else None,
        "prompts": [{"kind": k, "chars": int(c), "instr": int(i), "passage": int(pa), "grounded": int(g), "chain": int(ch)}
                    for k, c, i, pa, g, ch in prompts],
        "seconds": round(seconds, 1),
        "fallback": fallback[-1] if fallback else None,
        "source_tag": used[-1] if used else None,
        "chain_relation": relation[-1] if relation else None,
        "chain_turns": int(context[-1][0]) if context else 0,
        "chain_chars": int(context[-1][1]) if context else 0,
        "crash": crash,
        "host_pauses": 0,
        # docs/VOICE_PLAN.md A1 (V-3) and A5 (cache hits are reported apart from model answers).
        "first_chunk_words": int(chunk[0][0]) if chunk else None,
        "first_chunk_reason": chunk[0][1] if chunk else None,
        "first_chunk_ms": int(chunk[0][2]) if chunk else None,
        "first_chunk_text": chunk_text[0] if chunk_text else "",
        "cache_hit": bool(cache and cache[-1] == "1"),
    }


def route_of(result: dict) -> str:
    if not result["intents"]:
        return "out" if result["fallback"] == "OUT_OF_SYLLABUS" else ("vague" if result["fallback"] == "VAGUE" else "none")
    intent, topic = result["intents"][-1].split(":", 1)
    if intent == "DOUBT":
        # [KHUD]: the model judged the passages unrelated and answered from its own knowledge.
        # Answered without the passages ([KHUD], or untagged and not attributed): no sources shown.
        if topic == "ncert" and (result.get("source_tag") == "KHUD" or not result["sources"]):
            return "general"
        return "ncert" if topic == "ncert" else "curated"
    return INTENT_TO_ROUTE.get(intent, intent.lower())


SCRIPT_RANGES = {
    "devanagari": [("\u0900", "\u097f")],
    "tamil": [("\u0b80", "\u0bff")],
    "bengali": [("\u0980", "\u09ff")],
    "gurmukhi": [("\u0a00", "\u0a7f")],
    "gujarati": [("\u0a80", "\u0aff")],
    "odia": [("\u0b00", "\u0b7f")],
    "telugu": [("\u0c00", "\u0c7f")],
    "kannada": [("\u0c80", "\u0cff")],
    "malayalam": [("\u0d00", "\u0d7f")],
    "arabic": [("\u0600", "\u06ff"), ("\u0750", "\u077f"), ("\ufb50", "\ufdff"), ("\ufe70", "\ufeff")],
}


def script_ok(text: str, script: str) -> bool:
    if not text or not script:
        return True
    letters = [c for c in text if c.isalpha()]
    if not letters:
        return False
    latin = sum(c.isascii() for c in letters) / len(letters)
    if script == "latin":
        return latin > 0.8
    ranges = SCRIPT_RANGES.get(script)
    if not ranges:
        return True
    # Native-script answers may carry Latin acronyms (NCERT, pH): count the other letters only.
    native = [c for c in letters if not c.isascii()]
    if not native:
        return False
    share = sum(any(lo <= c <= hi for lo, hi in ranges) for c in native) / len(native)
    return share > 0.5 and latin < 0.5


# TextShaping.endsWithQuestion, ported (docs/REVAMP_SPEC.md §00.10.6).
QUESTION_WORDS = set("""kya kyun kyon kyu kaise kaisa kaisi kaun kaunsa kaunsi kaunse kitna kitni kitne kab kahan
kidhar kis kisne kisko kiska kiski kiske batao bataiye bataiyega bataoge bataenge क्या क्यों कैसे कैसा कैसी कौन
कौनसा कौनसी कितना कितनी कितने कब कहाँ कहां किस किसने किसको बताओ बताइए बताइये என்ன ஏன் எப்படி எது யார் எங்கே
எப்போது சொல்லுங்கள்""".split())


def ends_with_question(text: str) -> bool:
    t = text.strip().rstrip("\"'”’)]»")
    if not t:
        return False
    if t[-1] in "?？؟":
        return True
    parts = [p for p in re.split(r"(?<=[.!?।۔؟])\s+", t) if p.strip()]
    last = parts[-1] if parts else t
    words = re.sub(r"[^\w\s]", " ", last.lower()).split()
    return any(w in QUESTION_WORDS for w in words)


META_RE = re.compile(r"(?i)\bpassages?\b|पैसेज|\bcontext\b|\bNCERT\b|एनसीईआरटी|grounded block|keyword search")
QUESTION_WORDS = {"kya", "kyun", "kyon", "kaise", "kaun", "kitna", "kitni", "kitne", "batao", "bataiye",
                  "क्या", "क्यों", "कैसे", "कौन", "कितना", "कितनी", "बताइए"}
ABBREV = {"dr", "mr", "mrs", "ms", "prof", "st", "vs", "etc", "eg", "ie", "fig", "eq", "ch", "rs", "no"}


def first_chunk_rule(core: list[dict]) -> dict:
    """PM rule V-3: the measurable A1 keep gate over the eval transcripts.

    First chunk 6-12 words; it ends at a clause mark or the 8-word cap (or is a whole sentence);
    0 cuts inside a number or an abbreviation; 0 meta or question phrases spoken in it.
    """
    n = early = bad_len = splits = meta = question = 0
    offenders = []
    for r in core:
        text = (r.get("first_chunk_text") or "").strip()
        reason = r.get("first_chunk_reason")
        if not text or not reason:
            continue
        n += 1
        words = text.split()
        answer = r.get("answer") or ""
        if reason in ("clause", "cap"):
            early += 1
            if not 6 <= len(words) <= 12:
                bad_len += 1
                offenders.append(("length", text))
            # The answer goes on after the chunk: a cut between two digits or after an abbreviation.
            last = words[-1].rstrip(",;:")
            rest = answer[len(text):] if answer.startswith(text) else ""
            nxt = rest.strip().split(" ")[0] if rest.strip() else ""
            if (last[-1:].isdigit() and nxt[:1].isdigit()) or last.lower().rstrip(".") in ABBREV or \
                    (last[-1:].isdigit() and re.match(r"^(ohm|v|volt|a|w|watt|j|kg|m|cm|s|%)\b", nxt.lower() or "-")):
                splits += 1
                offenders.append(("split", text + " | " + nxt))
        # A whole first sentence is the old path (its own filters); V-3 is about the early cut.
        if reason not in ("clause", "cap"):
            continue
        if META_RE.search(text):
            meta += 1
            offenders.append(("meta", text))
        because = re.search(r"(?i)\b(kyunki|kyonki|because|isliye)\b|क्योंकि", text)
        if text.rstrip().endswith("?") or (not because and any(w.strip(",.?!").lower() in QUESTION_WORDS for w in words)):
            question += 1
            offenders.append(("question", text))
    return {
        "answers": n, "early": early, "length_out_of_6_12": bad_len, "splits_in_number_or_abbrev": splits,
        "meta_spoken": meta, "question_spoken": question,
        "keep": bad_len == 0 and splits == 0 and meta == 0 and question == 0,
        "offenders": offenders[:10],
    }


def score(item: dict, result: dict) -> dict:
    answer = result["answer"].lower()
    checks = {}
    route = route_of(result)
    checks["route"] = route in item["route"].split("|")
    if item.get("cite") and item["route"].split("|")[0] == "ncert" and route == "ncert":
        checks["cite"] = bool(result["sources"]) and bool(re.search(item["cite"], result["sources"][0]))
    if item.get("no_cite"):
        checks["no_cite"] = not result["sources"]
    if item.get("must"):
        checks["must"] = all(any(alt.lower() in answer for alt in group) for group in item["must"])
    if item.get("must_not"):
        checks["must_not"] = not any(w.lower() in answer for w in item["must_not"])
    if item.get("script") and route not in ("vague", "out"):
        checks["script"] = script_ok(result["answer"], item["script"])
    # §00.3: no student answer ends with a question (teacher items keep their class questions).
    if route in ("ncert", "general", "curated") and result["answer"] and item.get("mode", "STUDENT") != "TEACHER":
        checks["no_q_end"] = not ends_with_question(result["answer"])
    if item.get("chain") == "used":
        checks["chain"] = result["chain_turns"] >= 1
    elif item.get("chain") == "none":
        checks["chain"] = result["chain_turns"] == 0
    checks["no_crash"] = not result["crash"]
    passed = sum(checks.values())
    return {"checks": checks, "route": route, "score": passed / len(checks), "pass": all(checks.values())}


LINK_BACK = ["jaise humne", "jaisa humne", "as we just saw", "as we saw", "जैसे हमने", "जैसा हमने", "நாம் பார்த்தது போல"]


def reset(dev: Device, language: str, timeout: float = 10) -> None:
    """A fresh session for every item (docs/REVAMP_SPEC.md §0.8.6): "Naya session" clears the chain
    and any pending question; the language is set per item. Waits for the short greeting, so its
    `answer.text` can never be taken for the item's answer."""
    dev.clear_log()
    dev.dbg("new_session")
    deadline = time.time() + timeout
    while time.time() < deadline:
        joined = "\n".join(dev.log())
        if "SMOKE greeting.spoken kind=plain" in joined and "SMOKE answer.text" in joined:
            break
        time.sleep(0.3)
    dev.dbg("lang", language)
    time.sleep(0.3)


def start_session(dev: Device, timeout: float = 30) -> None:
    """Once per run: a guest session (Hinglish student) started in RAM, as if L and R were tapped.
    Nothing is seeded; no class, so retrieval stays identical to the baseline (grade=none)."""
    dev.clear_log()
    dev.dbg("session", "lang=HINGLISH role=STUDENT")
    deadline = time.time() + timeout
    while time.time() < deadline:
        if any("SMOKE session.start lang=HINGLISH role=STUDENT" in line for line in dev.log()):
            print("Guest session started (Hinglish student).", flush=True)
            time.sleep(1.0)
            return
        time.sleep(0.5)
    print("WARNING: session start not confirmed (no 'SMOKE session.start'); continuing.", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--serial", default="emulator-5580")
    parser.add_argument("--only", nargs="*")
    parser.add_argument("--timeout", type=float, default=120)
    parser.add_argument("--min-score", type=float, default=0.0)
    parser.add_argument("--label", default="")
    args = parser.parse_args()

    items = [json.loads(line) for line in QUESTIONS.read_text(encoding="utf-8").splitlines() if line.strip()]
    if args.only:
        items = [i for i in items if i["id"] in set(args.only)]
    dev = Device(args.serial)
    # Mute only emulators: on a real phone the owner's volume is not ours to change.
    if args.serial.startswith("emulator-"):
        dev.adb("shell", "cmd", "media_session", "volume", "--stream", "3", "--set", "0", check=False)
    start_session(dev)

    results = []
    for n, item in enumerate(items, 1):
        reset(dev, item.get("lang", "HINGLISH"))
        for setup in item.get("setup", []):
            ask(dev, setup, args.timeout)
        result = ask(dev, item["q"], args.timeout)
        verdict = score(item, result)
        results.append({"id": item["id"], "q": item["q"], **result, **verdict})
        mark = "PASS" if verdict["pass"] else "FAIL"
        failed = [k for k, v in verdict["checks"].items() if not v]
        print(f"[{n:>2}/{len(items)}] {mark} {item['id']:<28} route={verdict['route']:<8} "
              f"{result['seconds']:>5}s tag={result['source_tag'] or '-':<8}chain={result['chain_relation'] or '-'}/{result['chain_turns']} {'  failed: ' + ','.join(failed) if failed else ''}", flush=True)
        if not verdict["pass"]:
            print(f"        A: {result['answer'][:220]}", flush=True)
            if result["sources"]:
                print(f"        S: {result['sources'][0]}", flush=True)

    # The gate is the core set; the per-language items are reported apart (§00.10.6).
    core = [r for r, i in zip(results, items) if i.get("set") != "lang"]
    extra = [(r, i) for r, i in zip(results, items) if i.get("set") == "lang"]
    total = len(core)
    passed = sum(r["pass"] for r in core)
    mean = sum(r["score"] for r in core) / max(total, 1)
    by_check: dict[str, list[bool]] = {}
    for r in core:
        for k, v in r["checks"].items():
            by_check.setdefault(k, []).append(v)
    firsts = sorted(r["first_token_ms"] for r in core if r["first_token_ms"])

    def median(values):
        values = sorted(v for v in values if v is not None)
        return values[len(values) // 2] if values else None
    summary = {
        "label": args.label,
        "questions": total,
        "passed": passed,
        "mean_score": round(mean, 3),
        "checks": {k: f"{sum(v)}/{len(v)}" for k, v in by_check.items()},
        "median_first_token_ms": firsts[len(firsts) // 2] if firsts else None,
        "source_tags": {t: sum(1 for r in results if r.get("source_tag") == t) for t in ("NCERT", "KHUD", "UNTAGGED")},
        "host_pause_retries": sum(r.get("host_pauses", 0) for r in results),
        # §00.9: the per-stage split of the first-word wait.
        "median_gen_prep_ms": median(r.get("prep_ms") for r in core),
        "median_first_sentence_ms": median(r.get("first_sentence_ms") for r in core),
        "median_first_audio_ms": median(r.get("first_audio_ms") for r in core),
        "no_q_end": by_check.get("no_q_end") and f"{sum(by_check['no_q_end'])}/{len(by_check['no_q_end'])}",
    }
    summary["first_chunk"] = first_chunk_rule(core)
    summary["cache_hits"] = sum(1 for r in results if r.get("cache_hit"))
    kinds: dict[str, list[dict]] = {}
    for r in core:
        for pr in r.get("prompts", []):
            kinds.setdefault(pr["kind"], []).append(pr)
    summary["prompt_chars"] = {
        k: {f: median(p[f] for p in v) for f in ("chars", "instr", "passage", "grounded", "chain")} | {"n": len(v)}
        for k, v in kinds.items()
    }
    if extra:
        per_lang: dict[str, dict] = {}
        for r, i in extra:
            entry = per_lang.setdefault(i.get("lang", "?"), {"items": 0, "script": 0, "must": 0, "passed": 0})
            entry["items"] += 1
            entry["script"] += int(r["checks"].get("script", True))
            entry["must"] += int(r["checks"].get("must", True))
            entry["passed"] += int(r["pass"])
        for lang, entry in per_lang.items():
            entry["released_gate"] = entry["script"] / entry["items"] >= 0.8 and entry["must"] / entry["items"] >= 0.6
        summary["languages"] = per_lang
    # Reported, not gated (§0.8.6): link-backs in chained answers, and their first-word time.
    chained = [r for r, i in zip(results, items) if i.get("chain") == "used"]
    if chained:
        summary["chain_median_first_audio_ms"] = median(r.get("first_audio_ms") for r in chained)
    if chained:
        summary["refers_back"] = f"{sum(any(p in r['answer'].lower() for p in LINK_BACK) for r in chained)}/{len(chained)}"
        chain_firsts = sorted(r["first_token_ms"] for r in chained if r["first_token_ms"])
        summary["chain_median_first_token_ms"] = chain_firsts[len(chain_firsts) // 2] if chain_firsts else None

    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = ROOT / "artifacts"
    out.mkdir(exist_ok=True)
    (out / f"eval-{stamp}.json").write_text(json.dumps({"summary": summary, "results": results}, ensure_ascii=False, indent=1), encoding="utf-8")
    md = [f"# Eval {stamp} {args.label}", "", "```", json.dumps(summary, indent=1), "```", "",
          "| id | pass | route | failed checks | answer |", "|---|---|---|---|---|"]
    for r in results:
        failed = ",".join(k for k, v in r["checks"].items() if not v)
        md.append(f"| {r['id']} | {'✅' if r['pass'] else '❌'} | {r['route']} | {failed} | {r['answer'][:160].replace('|', '/')} |")
    (out / f"eval-{stamp}.md").write_text("\n".join(md) + "\n", encoding="utf-8")

    print()
    print(json.dumps(summary, ensure_ascii=False, indent=1))
    print(f"Report: artifacts/eval-{stamp}.md")
    return 0 if mean >= args.min_score else 1


if __name__ == "__main__":
    sys.exit(main())
