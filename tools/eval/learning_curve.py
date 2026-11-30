#!/usr/bin/env python3
"""VaniGuru learning curve: every eval run, over time, plus the next work list.

Collects every answer eval (artifacts/eval-*.json), speech eval (artifacts/stt-eval-*.md) and the
latest retrieval report (app/build/reports/retrieval-eval.md) into tools/eval/history.jsonl
(append-only, one line per run, deduplicated), then writes:

  artifacts/learning-curve.html   three small-multiple charts (answer score, retrieval hit@3,
                                  speech CER) with hover values and a data table, light + dark
  artifacts/next-work.md          what the latest runs got wrong: the input to the next tuning
                                  round (docs/LEARNING_AND_TRAINING.md, "the loop")

Usage: python3 tools/eval/learning_curve.py [--quiet]
"""
import argparse
import html
import json
import re
import sys
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ART = ROOT / "artifacts"
HISTORY = Path(__file__).with_name("history.jsonl")
RETRIEVAL = ROOT / "app/build/reports/retrieval-eval.md"
STAMP = re.compile(r"(\d{8}-\d{6})")
_QUESTIONS = Path(__file__).with_name("questions.jsonl")
FULL_RUN_MIN = int(0.9 * sum(1 for l in _QUESTIONS.read_text(encoding="utf-8").splitlines() if l.strip())) if _QUESTIONS.exists() else 1


def when(name: str) -> str | None:
    m = STAMP.search(name)
    return datetime.strptime(m.group(1), "%Y%m%d-%H%M%S").isoformat(timespec="minutes") if m else None


def collect() -> list[dict]:
    rows = []
    for f in sorted(ART.glob("eval-*.json")):
        try:
            d = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
        s = d.get("summary", {})
        if "mean_score" not in s or not s.get("questions"):
            continue
        # Targeted probes (--only a few ids) are not comparable with full runs.
        if s["questions"] < FULL_RUN_MIN:
            continue
        failed = [r["id"] for r in d.get("results", []) if not r.get("pass")]
        rows.append({"kind": "answers", "at": when(f.name), "source": f.name, "value": s["mean_score"],
                     "detail": f"{s.get('passed')}/{s.get('questions')}", "label": s.get("label", ""),
                     "failed": failed})
    for f in sorted(ART.glob("stt-eval-*.md")):
        m = re.search(r'"mean_cer":\s*([0-9.]+)', f.read_text(encoding="utf-8"))
        if m:
            rows.append({"kind": "speech", "at": when(f.name), "source": f.name, "value": float(m.group(1)),
                         "detail": "mean CER", "label": "", "failed": []})
    if RETRIEVAL.exists():
        text = RETRIEVAL.read_text(encoding="utf-8")
        m = re.search(r"hit@3 (\d+)/(\d+)", text)
        if m:
            at = datetime.fromtimestamp(RETRIEVAL.stat().st_mtime).isoformat(timespec="minutes")
            misses = re.findall(r"^\| (\S+) \| ❌", text, re.M)
            rows.append({"kind": "retrieval", "at": at, "source": f"retrieval-eval@{at}",
                         "value": int(m.group(1)) / int(m.group(2)), "detail": f"{m.group(1)}/{m.group(2)}",
                         "label": "", "failed": misses})
    return [r for r in rows if r["at"]]


def update_history(new: list[dict]) -> list[dict]:
    seen, rows = set(), []
    if HISTORY.exists():
        for line in HISTORY.read_text(encoding="utf-8").splitlines():
            if line.strip():
                r = json.loads(line)
                seen.add((r["kind"], r["source"]))
                rows.append(r)
    added = [r for r in new if (r["kind"], r["source"]) not in seen]
    if added:
        with HISTORY.open("a", encoding="utf-8") as h:
            for r in added:
                h.write(json.dumps(r, ensure_ascii=False) + "\n")
    return sorted(rows + added, key=lambda r: r["at"])


PANELS = [
    ("answers", "Answer quality — mean score per question (higher is better)", 0.8, 1.0, "{:.3f}", 0.9),
    ("retrieval", "Retrieval — right NCERT passage in top 3 (higher is better)", 0.0, 1.0, "{:.0%}", 0.8),
    ("speech", "Speech recognition — character error rate (lower is better)", 0.0, 0.2, "{:.1%}", 0.15),
]


def svg_panel(rows, title, lo, hi, fmt, gate, uid):
    w, h, pl, pr, pt, pb = 680, 210, 52, 16, 34, 34
    pts = [r for r in rows]
    if not pts:
        return f'<section class="panel"><h2>{html.escape(title)}</h2><p class="muted">No runs yet.</p></section>'
    lo = min(lo, min(p["value"] for p in pts)); hi = max(hi, max(p["value"] for p in pts))
    n = len(pts)
    x = lambda i: pl + (w - pl - pr) * (i / (n - 1) if n > 1 else 0.5)
    y = lambda v: pt + (h - pt - pb) * (1 - (v - lo) / (hi - lo or 1))
    grid = "".join(
        f'<line x1="{pl}" x2="{w - pr}" y1="{y(v):.1f}" y2="{y(v):.1f}" class="grid"/>'
        f'<text x="{pl - 8}" y="{y(v) + 4:.1f}" class="axis" text-anchor="end">{html.escape(fmt.format(v))}</text>'
        for v in (lo, (lo + hi) / 2, hi))
    gate_line = (f'<line x1="{pl}" x2="{w - pr}" y1="{y(gate):.1f}" y2="{y(gate):.1f}" class="gate"/>'
                 f'<text x="{w - pr}" y="{y(gate) - 5:.1f}" class="axis" text-anchor="end">gate {html.escape(fmt.format(gate))}</text>')
    path = "M" + " L".join(f"{x(i):.1f},{y(p['value']):.1f}" for i, p in enumerate(pts))
    dots = "".join(
        f'<circle cx="{x(i):.1f}" cy="{y(p["value"]):.1f}" r="4" class="dot"/>'
        f'<rect x="{x(i) - 14:.1f}" y="{pt}" width="28" height="{h - pt - pb}" class="hit" '
        f'data-tip="{html.escape(p["at"].replace("T", " "))} · {html.escape(fmt.format(p["value"]))} · {html.escape(p["detail"])}'
        f'{(" · " + html.escape(p["label"])) if p["label"] else ""}"/>'
        for i, p in enumerate(pts))
    last = pts[-1]
    label = (f'<text x="{x(n - 1):.1f}" y="{y(last["value"]) - 10:.1f}" class="value" text-anchor="end">'
             f'{html.escape(fmt.format(last["value"]))}</text>')
    xa = (f'<text x="{pl}" y="{h - 10}" class="axis">{html.escape(pts[0]["at"][:10])}</text>'
          f'<text x="{w - pr}" y="{h - 10}" class="axis" text-anchor="end">{html.escape(last["at"][:10])} · {n} runs</text>')
    return (f'<section class="panel"><h2>{html.escape(title)}</h2>'
            f'<svg viewBox="0 0 {w} {h}" role="img" aria-label="{html.escape(title)}" id="{uid}">'
            f'{grid}{gate_line}<path d="{path}" class="line"/>{dots}{label}{xa}</svg></section>')


CSS = """
:root{--surface:#fcfcfb;--ink:#0b0b0b;--ink2:#52514e;--grid:#e6e5e1;--s1:#2a78d6;--gate:#b9b8b2}
@media (prefers-color-scheme:dark){:root{--surface:#1a1a19;--ink:#f0efec;--ink2:#c3c2b7;--grid:#383835;--s1:#3987e5;--gate:#6b6a65}}
body{margin:0;padding:24px;background:var(--surface);color:var(--ink);font:14px/1.4 system-ui,sans-serif;max-width:760px}
h1{font-size:20px;margin:0 0 4px}.muted{color:var(--ink2)}h2{font-size:14px;font-weight:600;margin:20px 0 4px}
svg{width:100%;height:auto;overflow:visible}.grid{stroke:var(--grid);stroke-width:1}.gate{stroke:var(--gate);stroke-dasharray:4 4}
.axis{fill:var(--ink2);font-size:11px}.value{fill:var(--ink);font-size:12px;font-weight:600}
.line{fill:none;stroke:var(--s1);stroke-width:2;stroke-linejoin:round}.dot{fill:var(--s1);stroke:var(--surface);stroke-width:2}
.hit{fill:transparent;cursor:crosshair}#tip{position:fixed;pointer-events:none;background:var(--ink);color:var(--surface);padding:4px 8px;border-radius:4px;font-size:12px;display:none}
table{border-collapse:collapse;margin-top:20px;font-size:12px}td,th{padding:3px 10px 3px 0;text-align:left;border-bottom:1px solid var(--grid)}th{color:var(--ink2);font-weight:600}
"""
JS = """
const tip=document.getElementById('tip');
document.querySelectorAll('.hit').forEach(r=>{r.addEventListener('mousemove',e=>{tip.textContent=r.dataset.tip;tip.style.display='block';tip.style.left=(e.clientX+12)+'px';tip.style.top=(e.clientY-28)+'px'});r.addEventListener('mouseleave',()=>tip.style.display='none')});
"""


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--quiet", action="store_true")
    args = ap.parse_args()
    ART.mkdir(exist_ok=True)
    rows = update_history(collect())
    panels = "".join(svg_panel([r for r in rows if r["kind"] == k], t, lo, hi, f, g, f"p{i}")
                     for i, (k, t, lo, hi, f, g) in enumerate(PANELS))
    table = "".join(f"<tr><td>{html.escape(r['at'].replace('T', ' '))}</td><td>{r['kind']}</td>"
                    f"<td>{r['value']:.3f}</td><td>{html.escape(r['detail'])}</td><td>{html.escape(r['label'])}</td></tr>"
                    for r in reversed(rows))
    page = (f"<!doctype html><meta charset=utf-8><title>VaniGuru learning curve</title><style>{CSS}</style>"
            f"<h1>VaniGuru learning curve</h1><p class=muted>Every eval run on the emulator and host, oldest to newest. "
            f"Dashed line: the gate a change must keep. Source: tools/eval/history.jsonl.</p>{panels}"
            f"<h2>All runs</h2><table><tr><th>When</th><th>Eval</th><th>Value</th><th>Detail</th><th>Label</th></tr>{table}</table>"
            f"<div id=tip></div><script>{JS}</script>")
    (ART / "learning-curve.html").write_text(page, encoding="utf-8")

    latest = {k: next((r for r in reversed(rows) if r["kind"] == k), None) for k, *_ in PANELS}
    lines = ["# Next work list", "", "Generated by tools/eval/learning_curve.py from the latest run of each eval.", ""]
    for k, title, *_ in PANELS:
        r = latest[k]
        if not r:
            continue
        lines.append(f"## {title.split(' —')[0]} ({r['at'].replace('T', ' ')}, {r['detail']})")
        lines += [f"- [ ] `{f}`" for f in r["failed"]] or ["- nothing failing"]
        lines.append("")
    lines += ["For each item: reproduce with `--only <id>`, fix the glossary / threshold / prompt / curated text,",
              "then keep the change only if `scripts/eval_all.sh` still passes every gate."]
    (ART / "next-work.md").write_text("\n".join(lines) + "\n", encoding="utf-8")

    if not args.quiet:
        for k, *_ in PANELS:
            r = latest[k]
            if r:
                print(f"{k:<10} latest {r['value']:.3f} ({r['detail']})  runs={sum(1 for x in rows if x['kind'] == k)}")
        print("Charts: artifacts/learning-curve.html   Work list: artifacts/next-work.md")
    return 0


if __name__ == "__main__":
    sys.exit(main())
