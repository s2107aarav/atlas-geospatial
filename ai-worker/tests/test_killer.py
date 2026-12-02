"""Phase 16: killer-case scoring math on canned payloads (no backend)."""
from benchmark.killer import (
    ir_completion, contradiction_recall, gap_recall, entity_accuracy,
    timeline_accuracy, attribution_rate, refusal_correct, replay_equal,
    summarize,
)


def test_ir():
    v, d = ir_completion([{"code": "IR-001", "status": "ANSWERED"},
                          {"code": "IR-002", "status": "OPEN"}])
    assert v == 0.5 and d == {"IR-001": "ANSWERED", "IR-002": "OPEN"}
    assert ir_completion([])[0] == 0.0


def test_contradiction():
    v, _ = contradiction_recall([{"id": "h1", "contradictionDetected": True}], ["h1"])
    assert v == 1.0
    v, _ = contradiction_recall([{"id": "h1", "contradictionDetected": False}], ["h1"])
    assert v == 0.0
    assert contradiction_recall([], [])[0] == 1.0


def test_gap():
    v, _ = gap_recall([{"description": "No imagery May-June"}], ["may-june"])
    assert v == 1.0
    v, _ = gap_recall([{"description": "No imagery May-June"}], ["december"])
    assert v == 0.0


def test_entity():
    cands = {"fac": [{"resolution": "PROBABLE"}], "buf": [{"resolution": "POSSIBLE"}]}
    v, d = entity_accuracy(cands, {"fac": "PROBABLE", "buf": "POSSIBLE"})
    assert v == 1.0
    v, _ = entity_accuracy(cands, {"fac": "CONFIRMED", "buf": "POSSIBLE"})
    assert v == 0.5


def test_timeline():
    evs = [{"title": "Survey"}, {"title": "Clearing"}]
    assert timeline_accuracy(evs, ["Survey", "Clearing"])[0] == 1.0
    assert timeline_accuracy(evs, ["Clearing", "Survey"])[0] == 0.0


def test_attribution_and_refusal():
    v, _ = attribution_rate({"statements": 4, "cited": 4, "attributionRate": 1.0})
    assert v == 1.0
    assert attribution_rate({"statements": 0})[0] is None
    assert refusal_correct([{"tag": "INSUFFICIENT_EVIDENCE"}])[0] is True
    assert refusal_correct([{"tag": "SOURCE_FACT"}])[0] is False
    assert refusal_correct([])[0] is False


def test_replay_and_summary():
    assert replay_equal({"bundleHash": "ab"}, {"bundleHash": "ab"})[0] is True
    assert replay_equal({"bundleHash": "ab"}, {"bundleHash": "cd"})[0] is False
    out = summarize({"ir": (1.0, {}), "contradiction": (0.5, {}),
                     "entity": (0.9, {}), "refusal": (True, {})})
    assert out["ir"]["pass"] is True
    assert out["contradiction"]["pass"] is False
    assert out["entity"]["pass"] is None  # no bar: informational
    assert out["refusal"]["pass"] is True
