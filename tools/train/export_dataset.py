#!/usr/bin/env python3
"""Export a supervised fine-tuning dataset from what VaniGuru already knows is right.

Nothing here trains a model. It assembles the data a future fine-tune (LoRA on Gemma, see
docs/LEARNING_AND_TRAINING.md) would need, from three sources that are already checked:

  1. curated   — the 12 hand-written NCERT topics in NcertSeedData.kt: "<title> samjhao" → the
                 curated Hinglish explanation, plus the Socratic check question and its praise.
  2. verified  — every answer the model gave that PASSED the device eval (artifacts/eval-*.json):
                 question → answer, with its route and sources. Deduplicated per question, newest
                 passing answer kept.
  3. to_label  — every question the eval FAILED, with the model's wrong answer and the failed
                 checks, for a person to write the correct answer (then move it to verified).

Writes ~/vaniguru-models/train/ (outside git):
  sft.jsonl       {"messages":[{"role":"user",...},{"role":"assistant",...}], "meta":{...}}
  to_label.jsonl  {"question", "model_answer", "failed_checks", "must", "id"}
  README.md       counts, sources and how to use it
Usage: python3 tools/train/export_dataset.py [--out DIR]
"""
import argparse
import json
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SEED = ROOT / "app/src/main/java/com/vaniguru/app/data/db/NcertSeedData.kt"
QUESTIONS = ROOT / "tools/eval/questions.jsonl"
DEFAULT_OUT = Path(os.environ.get("VANIGURU_MODELS", Path.home() / "vaniguru-models")) / "train"


def kotlin_string(block: str, field: str) -> str | None:
    """The value of `field = "..." + "..."` (string concatenation) inside one topic block."""
    m = re.search(rf'\b{field}\s*=\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)', block)
    if not m:
        return None
    return "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))).replace('\\"', '"').replace("\\n", " ")


def curated() -> list[dict]:
    text = SEED.read_text(encoding="utf-8")
    blocks = re.split(r'\n\s*id = "', text)[1:]
    out = []
    for b in blocks:
        tid = b.split('"', 1)[0]
        title, expl = kotlin_string(b, "title"), kotlin_string(b, "hinglishExplanation")
        q, praise = kotlin_string(b, "socraticQuestion"), kotlin_string(b, "socraticPraise")
        teacher = kotlin_string(b, "teacherAnalogy")
        if title and expl:
            out.append(pair(f"{title} samjhao", f"{expl} {q or ''}".strip(), "curated", tid))
        if q and praise:
            out.append(pair(f"Tumne poocha: {q} Mera jawab sahi hai. Ab aage batao.", praise, "curated-praise", tid))
        if title and teacher:
            out.append(pair(f"Teacher: {title} ko gaon ke example se kaise samjhau?", teacher, "curated-teacher", tid))
    return out


def pair(user: str, assistant: str, source: str, ident: str, **meta) -> dict:
    return {"messages": [{"role": "user", "content": user}, {"role": "assistant", "content": assistant}],
            "meta": {"source": source, "id": ident, **meta}}


def from_evals() -> tuple[list[dict], list[dict]]:
    expected = {}
    if QUESTIONS.exists():
        for line in QUESTIONS.read_text(encoding="utf-8").splitlines():
            if line.strip():
                q = json.loads(line)
                expected[q["id"]] = q
    passed, failed = {}, {}
    for f in sorted((ROOT / "artifacts").glob("eval-*.json")):   # oldest first: newer wins
        try:
            results = json.loads(f.read_text(encoding="utf-8")).get("results", [])
        except (OSError, ValueError):
            continue
        for r in results:
            if not r.get("answer"):
                continue
            if r.get("pass"):
                passed[r["id"]] = pair(r["q"], r["answer"], "verified", r["id"], route=r.get("route"),
                                       sources=r.get("sources", []), eval_file=f.name)
                failed.pop(r["id"], None)
            elif r["id"] not in passed:
                failed[r["id"]] = {"id": r["id"], "question": r["q"], "model_answer": r["answer"],
                                   "failed_checks": [k for k, v in r.get("checks", {}).items() if not v],
                                   "must": expected.get(r["id"], {}).get("must", []), "eval_file": f.name}
    return list(passed.values()), list(failed.values())


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = ap.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    cur = curated()
    ver, lab = from_evals()
    with (args.out / "sft.jsonl").open("w", encoding="utf-8") as h:
        for row in cur + ver:
            h.write(json.dumps(row, ensure_ascii=False) + "\n")
    with (args.out / "to_label.jsonl").open("w", encoding="utf-8") as h:
        for row in lab:
            h.write(json.dumps(row, ensure_ascii=False) + "\n")
    (args.out / "README.md").write_text(
        f"# VaniGuru fine-tuning data\n\nGenerated by tools/train/export_dataset.py.\n\n"
        f"- sft.jsonl: {len(cur)} curated pairs + {len(ver)} eval-verified model answers\n"
        f"- to_label.jsonl: {len(lab)} failed eval questions awaiting a human-written answer\n\n"
        "Format: chat messages (user/assistant), one JSON object per line, ready for a LoRA trainer.\n"
        "Hold out tools/eval/questions.jsonl ids from training if the same eval is used to judge the result.\n"
        "See docs/LEARNING_AND_TRAINING.md for the training path and its caveats.\n", encoding="utf-8")
    print(f"sft.jsonl: {len(cur)} curated + {len(ver)} verified   to_label.jsonl: {len(lab)}   -> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
