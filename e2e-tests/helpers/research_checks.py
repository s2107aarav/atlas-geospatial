"""Assertions shared by the deployed-workflow reproduction checks."""
from collections import Counter


GROUPS = {
    "promotion_control": "Valid promotion",
    "synthetic_promotion": "Synthetic promotion blocked",
    "stance_contradiction": "Stance contradiction and matched controls",
    "invalid_claim": "Invalid claim references rejected",
}


def check_deployed_results(result):
    assert result["protocol"] == "P2-deployed-workflow"
    assert not {"A0", "A1", "A2", "A3"}.intersection(result)
    cases = result["cases"]
    assert len(cases) == result["total_cases"] == 32
    assert len({row["case"] for row in cases}) == len(cases)
    totals = Counter(row["group"] for row in cases)
    assert totals == dict.fromkeys(GROUPS, 8)
    assert result["passed"] is True
    assert all(row["passed"] and row["expected"] == row["observed"] for row in cases)
    stance_cases = [row for row in cases if row["group"] == "stance_contradiction"]
    assert sum(row["observed"] is True for row in stance_cases) == 4
    claims = result["claim_persistence_control"]
    assert len(claims["expected_ids"]) == 1 and claims["observed_ids"] == claims["expected_ids"]
    return totals
