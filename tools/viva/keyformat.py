"""The grader key format (VIVA_SPEC §3.5, §6.3) as one checkable contract, shared by the pack writer and the tests."""
from __future__ import annotations

OBJECTIVE = {"mcq", "fill", "tf", "match"}
OPEN = {"short", "long"}


def validate_key(row: dict) -> list[str]:
    """Problems with one item's key; [] when it is well formed."""
    p: list[str] = []
    t = row.get("type")
    a = row.get("answer")
    if t not in OBJECTIVE | OPEN:
        p.append(f"type {t!r}")
    if not (row.get("support") or "").strip():
        p.append("no support")
    if t == "mcq":
        opts = row.get("options") or []
        if not (3 <= len(opts) <= 5) or any(not str(o).strip() for o in opts):
            p.append("mcq options")
        if not isinstance(a, dict) or not isinstance(a.get("index"), int) or not 0 <= a["index"] < len(opts):
            p.append("mcq index")
    elif t == "tf":
        if not isinstance(a, dict) or not isinstance(a.get("value"), bool):
            p.append("tf value")
    elif t == "fill":
        blanks = a.get("blanks") if isinstance(a, dict) else None
        if not blanks or not all(isinstance(b, list) and b and all(isinstance(x, str) and x.strip() for x in b) for b in blanks):
            p.append("fill blanks")
        if (row.get("stem") or "").count("____") != len(blanks or []):
            p.append("fill blank count")
    elif t == "match":
        pairs = row.get("pairs") or []
        if len(pairs) < 3 or any(not (x.get("l") and x.get("r")) for x in pairs):
            p.append("match pairs")
        if len({x.get("r") for x in pairs}) != len(pairs):
            p.append("match not a permutation")
    elif t in OPEN:
        ref = row.get("ref_answer") or ""
        if not ref.strip() or len(ref.split()) > 31:
            p.append("ref_answer")
        kps = row.get("key_points") or []
        if not 1 <= len(kps) <= 4:
            p.append("key point count")
        else:
            if abs(sum(float(k.get("w", 0)) for k in kps) - 1.0) > 0.02:
                p.append("weights do not sum to 1")
            for k in kps:
                if not (k.get("t") or "").strip() or not isinstance(k.get("must"), bool):
                    p.append("key point t/must")
                if not isinstance(k.get("alias"), list) or not k["alias"] or not all(isinstance(x, str) and x for x in k["alias"]):
                    p.append("key point alias")
                if not isinstance(k.get("wrong"), list):
                    p.append("key point wrong")
                if set(map(str.lower, k.get("alias") or [])) & set(map(str.lower, k.get("wrong") or [])):
                    p.append("alias and wrong overlap")
    return sorted(set(p))
