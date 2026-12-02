#!/usr/bin/env python3
"""Killer-case scorer: 9 metrics from public-API payloads (pure functions).

Each function takes already-fetched JSON (dicts/lists) plus planted
expectations, returns (value, detail). No network here — the live driver
(scripts/score_killer_case.sh) fetches and calls these. Unit-tested with
canned payloads in ai-worker/tests/test_killer.py.
"""
import json
import sys


def ir_completion(requirements):
    """requirements: [{code, status}]. Returns (fraction_advanced, {code: status})."""
    reqs = list(requirements or [])
    if not reqs:
        return 0.0, {}
    advanced = sum(1 for r in reqs if str(r.get("status", "OPEN")) != "OPEN")
    return advanced / len(reqs), {r.get("code"): r.get("status") for r in reqs}


def contradiction_recall(hypothesis_details, expect_conflicted_ids):
    """details: [{id, contradictionDetected}]. 1.0 iff every expected id flags."""
    by_id = {str(h.get("id")): bool(h.get("contradictionDetected")) for h in hypothesis_details}
    want = [str(i) for i in expect_conflicted_ids]
    if not want:
        return 1.0, {"note": "no planted conflicts"}
    hit = sum(1 for i in want if by_id.get(i, False))
    return hit / len(want), {"hit": hit, "want": len(want)}


def gap_recall(gaps, planted_substrings):
    """gaps: [{description}]. 1.0 iff every planted substring appears."""
    texts = " ||| ".join(str(g.get("description", "")) for g in (gaps or [])).lower()
    want = [s for s in planted_substrings if s]
    if not want:
        return 1.0, {"note": "no planted gaps"}
    hit = sum(1 for s in want if s.lower() in texts)
    return hit / len(want), {"hit": hit, "want": len(want)}


def entity_accuracy(candidates_by_entity, expected_min_grade):
    """candidates: {entityKey: [{resolution}]}. Grade order REJECTED < UNRESOLVED
    < POSSIBLE < PROBABLE < CONFIRMED. 1.0 iff every entity's top candidate
    meets its expected minimum."""
    order = ["REJECTED", "UNRESOLVED", "POSSIBLE", "PROBABLE", "CONFIRMED"]
    total, ok, detail = 0, 0, {}
    for key, cands in (candidates_by_entity or {}).items():
        total += 1
        top = (cands or [{}])[0].get("resolution", "UNRESOLVED")
        want = (expected_min_grade or {}).get(key, "POSSIBLE")
        good = order.index(top) >= order.index(want) if top in order and want in order else False
        detail[key] = {"top": top, "want": want, "pass": good}
        ok += 1 if good else 0
    return (ok / total) if total else 1.0, detail


def timeline_accuracy(events, expected_title_order):
    """events: [{title}] in returned (chronological) order."""
    got = [str(e.get("title")) for e in (events or [])]
    want = [str(t) for t in expected_title_order]
    if not want:
        return 1.0, {"note": "no planted order"}
    pos = {t: i for i, t in enumerate(got)}
    ordered = all(t in pos for t in want) and all(
        pos[want[i]] < pos[want[i + 1]] for i in range(len(want) - 1))
    return (1.0 if ordered else 0.0), {"got": got, "want": want}


def attribution_rate(grounding):
    """grounding: metrics payload. Returns (rate, refused_too_thin)."""
    g = grounding or {}
    stmts = g.get("statements", 0) or 0
    if not stmts:
        return None, {"note": "no batches yet — run a draft first"}
    return g.get("attributionRate"), {"cited": g.get("cited"), "statements": stmts}


def refusal_correct(draft_sentences):
    """True iff every sentence on an evidenceless hypothesis is INSUFFICIENT_EVIDENCE."""
    ss = list(draft_sentences or [])
    if not ss:
        return False, {"note": "no sentences"}
    ok = all(s.get("tag") == "INSUFFICIENT_EVIDENCE" for s in ss)
    return ok, {"n": len(ss)}


def replay_equal(export_a, export_b):
    """Two exports equal iff bundle hashes match."""
    ha = (export_a or {}).get("bundleHash")
    hb = (export_b or {}).get("bundleHash")
    return (ha is not None and ha == hb), {"a": ha, "b": hb}


def summarize(results):
    """results: {metric: (value, detail)}. PASS bars per protocol."""
    bars = {"ir": 1.0, "contradiction": 1.0, "attribution": 1.0,
            "refusal": True, "replay": True}
    out = {}
    for k, (v, d) in results.items():
        bar = bars.get(k)
        passed = (v is not None and bar is not None and (
            v >= bar if isinstance(bar, float) else v == bar)) \
            if k in bars else None
        out[k] = {"value": v, "pass": passed, "detail": d}
    return out


def main():
    print(json.dumps({"error": "use scripts/score_killer_case.sh against a live stack; "
                               "pure functions tested in test_killer.py"}))
    return 2


if __name__ == "__main__":
    sys.exit(main())
