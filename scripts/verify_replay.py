#!/usr/bin/env python3
"""Verify a replay/2 snapshot or a historical replay/1 snapshot offline."""
import argparse
import hashlib
import json
import math
import uuid
from datetime import datetime, timezone
from decimal import Decimal
from pathlib import Path

CASE_TABLES = {
    "requirement", "evidence", "entity", "event", "hypothesis", "collection_gap",
    "planned_action", "grounding_audit", "copilot_output", "investigation_journal",
    "signoff", "stac_scene", "assessment_claim",
}
REFERENCES = (
    ("entity", "merged_into", "entity", True),
    ("entity_alias", "entity_id", "entity", False),
    ("entity_evidence", "entity_id", "entity", False),
    ("entity_evidence", "evidence_id", "evidence", False),
    ("event_evidence", "event_id", "event", False),
    ("event_evidence", "evidence_id", "evidence", False),
    ("hypothesis_evidence", "hypothesis_id", "hypothesis", False),
    ("hypothesis_evidence", "evidence_id", "evidence", False),
    ("ach_cell", "hypothesis_id", "hypothesis", False),
    ("ach_cell", "evidence_id", "evidence", False),
    ("evidence_promotion", "evidence_id", "evidence", False),
    ("planned_action", "gap_id", "collection_gap", True),
)
ARRAY_REFERENCES = (
    ("planned_action", "hypothesis_ids", "hypothesis"),
    ("planned_action", "result_evidence_ids", "evidence"),
    ("assessment_claim", "evidence_ids", "evidence"),
)
TABLES = CASE_TABLES | {"investigation"} | {source for source, *_ in REFERENCES}
EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)


def sha(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key {key!r}")
        result[key] = value
    return result


def canonical(value):
    if isinstance(value, dict):
        keys = sorted(value, key=lambda key: key.encode("utf-16-be"))
        return "{" + ",".join(f"{canonical(key)}:{canonical(value[key])}" for key in keys) + "}"
    if isinstance(value, list):
        return "[" + ",".join(map(canonical, value)) + "]"
    if isinstance(value, float):
        if not math.isfinite(value):
            raise ValueError("non-finite JSON number")
        number = Decimal(repr(value))
        if value and (abs(value) < 1e-3 or abs(value) >= 1e7):
            mantissa, exponent = f"{number.normalize():E}".split("E")
            return f"{mantissa if '.' in mantissa else mantissa + '.0'}E{int(exponent)}"
        fixed = format(number, "f")
        return fixed if "." in fixed else fixed + ".0"
    return json.dumps(value, ensure_ascii=False, allow_nan=False)


def verify(bundle):
    if not isinstance(bundle, dict) or bundle.get("version") not in ("replay/1", "replay/2"):
        raise ValueError("unsupported replay version")
    expected_tables = TABLES if bundle["version"] == "replay/2" else TABLES - {"assessment_claim"}
    tables = bundle.get("tables")
    if (not isinstance(tables, dict) or set(tables) != expected_tables
            or any(not isinstance(rows, list) or not all(isinstance(row, dict) for row in rows)
                   for rows in tables.values())):
        raise ValueError("invalid replay table manifest")
    if bundle.get("bundleHash") != sha(canonical(tables)):
        raise ValueError("bundleHash mismatch")
    iid = bundle.get("investigationId")
    if (not isinstance(iid, str) or str(uuid.UUID(iid)) != iid
            or len(tables["investigation"]) != 1 or tables["investigation"][0].get("id") != iid):
        raise ValueError("investigationId must match the single investigation row")
    counts = {name: len(rows) for name, rows in tables.items()}
    models = sorted({f"{row['model_id']}@{row.get('model_revision') or 'null'}"
                     for row in tables["evidence"] if row.get("model_id") is not None})
    if counts != bundle.get("counts") or models != bundle.get("modelVersions"):
        raise ValueError("counts or modelVersions do not match the tables")
    for name in CASE_TABLES & tables.keys():
        if any(row.get("investigation_id") != iid for row in tables[name]):
            raise ValueError(f"{name} contains a row outside the investigation")

    def ids(table):
        return {r["id"] for r in tables[table] if isinstance(r.get("id"), str)}

    for source, column, target, optional in REFERENCES:
        known = ids(target)
        for row in tables[source]:
            ref = row.get(column)
            if optional and ref is None:
                continue
            if not isinstance(ref, str) or ref not in known:
                raise ValueError(f"{source}.{column} must refer to a row in {target}")
    for source, column, target in ARRAY_REFERENCES:
        known = ids(target)
        for row in tables.get(source, []):
            refs = row.get(column)
            if refs is None and source != "assessment_claim":
                continue
            if not isinstance(refs, list) or any(not isinstance(ref, str) or ref not in known for ref in refs):
                raise ValueError(f"{source}.{column} must contain references to {target}")

    prior = None
    for row in tables["investigation_journal"]:
        when = datetime.fromisoformat(row["created_at"])
        if when.tzinfo is None:
            raise ValueError("journal timestamp has no timezone")
        elapsed = when - EPOCH
        millis = (elapsed.days * 86400 + elapsed.seconds) * 1000 + elapsed.microseconds // 1000
        material = "|".join((prior or "-", iid, row["actor"], row["action"],
                             row.get("detail") or "", str(millis)))
        if row.get("prev_hash") != prior or row.get("hash") != sha(material):
            raise ValueError(f"journal chain broken at {row.get('id')}")
        prior = row["hash"]
    return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    args = parser.parse_args()
    try:
        with args.bundle.open(encoding="utf-8") as stream:
            bundle = json.load(stream, object_pairs_hook=unique_object)
        counts = verify(bundle)
    except (OSError, ValueError, TypeError, KeyError, OverflowError) as exc:
        print(f"INVALID: {exc}")
        return 1
    print(f"VALID: {bundle['bundleHash'][:16]} ({sum(counts.values())} rows)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
