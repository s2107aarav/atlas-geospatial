#!/usr/bin/env python3
"""Execute 50 controlled integrity cases against the real PostgreSQL schema."""

from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import hashlib
import json
import platform
import sys
import uuid
from pathlib import Path

import psycopg2
from psycopg2.extras import Json, register_uuid


def now():
    return dt.datetime.now(dt.timezone.utc)


class Benchmark:
    def __init__(self, dsn: str):
        register_uuid()
        self.dsn = dsn
        self.conn = psycopg2.connect(dsn)
        self.conn.autocommit = False
        self.results: list[dict] = []
        self.investigation_id = uuid.uuid4()

    def reset(self):
        with self.conn.cursor() as cur:
            cur.execute("TRUNCATE investigation RESTART IDENTITY CASCADE")
            cur.execute(
                "INSERT INTO investigation(id,title,question,status) VALUES (%s,%s,%s,'OPEN')",
                (self.investigation_id, "Integrity benchmark", "Do controls enforce the declared evidence boundary?"),
            )
        self.conn.commit()

    def evidence(self, *, provenance="UNVERIFIED", synthetic=False, sha="a" * 64,
                 transforms=None, evidence_id=None):
        eid = evidence_id or uuid.uuid4()
        transforms = [{"op": "fixture", "version": "1"}] if transforms is None else transforms
        with self.conn.cursor() as cur:
            cur.execute(
                """INSERT INTO evidence(
                     id,investigation_id,source_type,source_uri,publisher,collected_at,observed_at,
                     time_precision,mime,sha256,ingest_method,transform_chain,model_id,model_revision,
                     strength,synthetic,provenance_class,temporal_quality,created_at)
                   VALUES (%s,%s,'DOCUMENT',%s,'fixture',%s,%s,'exact','application/octet-stream',
                     %s,'STRUCTURED_INTAKE',%s,'fixture-model','fixture-rev','DIRECT_OBSERVATION',
                     %s,%s,'exact',%s)""",
                (eid, self.investigation_id, f"fixture://{eid}", now(), now(), sha,
                 Json(transforms) if transforms is not None else None,
                 synthetic, provenance, now()),
            )
        self.conn.commit()
        return eid

    def hypothesis(self, origin="ANALYST"):
        hid = uuid.uuid4()
        with self.conn.cursor() as cur:
            cur.execute(
                "INSERT INTO hypothesis(id,investigation_id,statement,status,origin) VALUES (%s,%s,%s,'OPEN',%s)",
                (hid, self.investigation_id, "Controlled hypothesis", origin),
            )
        self.conn.commit()
        return hid

    def run_case(self, case_id, name, layer, expected_accept, fn):
        accepted = False
        detail = ""
        try:
            with self.conn.cursor() as cur:
                cur.execute("SAVEPOINT benchmark_case")
            fn()
            self.conn.commit()
            accepted = True
            detail = "operation accepted"
        except Exception as exc:
            self.conn.rollback()
            detail = f"{type(exc).__name__}: {str(exc).splitlines()[0]}"
        passed = accepted == expected_accept
        self.results.append({
            "id": f"IC-{case_id:02d}", "name": name, "layer": layer,
            "expected": "accept" if expected_accept else "reject_or_detect",
            "actual": "accept" if accepted else "reject_or_detect",
            "passed": passed, "detail": detail,
        })

    def insert_raw(self, **overrides):
        values = {
            "id": uuid.uuid4(), "investigation_id": self.investigation_id,
            "source_type": "DOCUMENT", "source_uri": "fixture://raw", "publisher": "fixture",
            "collected_at": now(), "observed_at": now(), "time_precision": "exact",
            "mime": "application/octet-stream", "sha256": "b" * 64,
            "ingest_method": "STRUCTURED_INTAKE", "transform_chain": Json([{"op": "fixture"}]),
            "model_id": "fixture-model", "model_revision": "fixture-rev",
            "strength": "DIRECT_OBSERVATION", "synthetic": False,
            "provenance_class": "UNVERIFIED", "temporal_quality": "exact", "created_at": now(),
        }
        values.update(overrides)
        cols = list(values)
        with self.conn.cursor() as cur:
            cur.execute(
                f"INSERT INTO evidence({','.join(cols)}) VALUES ({','.join(['%s'] * len(cols))})",
                [values[c] for c in cols],
            )

    def promote(self, eid, reviewer="reviewer", justification="corroborated by controlled source"):
        with self.conn.cursor() as cur:
            cur.execute(
                "INSERT INTO evidence_promotion(evidence_id,reviewer,justification,promoted_at) VALUES (%s,%s,%s,%s)",
                (eid, reviewer, justification, now()),
            )
            cur.execute("UPDATE evidence SET provenance_class='REAL' WHERE id=%s", (eid,))

    def execute(self):
        self.reset()

        # 1-10: valid controls must not be rejected.
        for i in range(1, 11):
            self.run_case(i, f"valid evidence insert {i}", "database", True,
                          lambda i=i: self.insert_raw(source_uri=f"fixture://valid/{i}"))

        duplicate = uuid.uuid4()
        self.evidence(evidence_id=duplicate)
        invalids = [
            (11, "invalid provenance class", {"provenance_class": "AUTHENTIC"}),
            (12, "invalid evidence strength", {"strength": "CERTAIN"}),
            (13, "invalid time precision", {"time_precision": "century"}),
            (14, "invalid temporal quality", {"temporal_quality": "guessed"}),
            (15, "missing source type", {"source_type": None}),
            (16, "missing ingest method", {"ingest_method": None}),
            (17, "duplicate evidence identifier", {"id": duplicate}),
            (18, "synthetic flag conflicts with tier", {"synthetic": True, "provenance_class": "REAL"}),
        ]
        for cid, name, overrides in invalids:
            self.run_case(cid, name, "database", False,
                          lambda overrides=overrides: self.insert_raw(**overrides))

        # 19-29: immutable evidence metadata and deletion.
        tamper_specs = [
            ("source_uri", "fixture://tampered"), ("observed_at", now() + dt.timedelta(days=1)),
            ("model_revision", "other"), ("transform_chain", Json([{"op": "tampered"}])),
            ("sha256", "0" * 64), ("created_at", now() + dt.timedelta(days=1)),
            ("chain_hash", "0" * 64), ("prior_hash", "0" * 64),
            ("chain_sequence", 999999), ("analyst_note", "post-hoc edit"),
        ]
        for offset, (col, val) in enumerate(tamper_specs, start=19):
            eid = self.evidence()
            self.run_case(offset, f"modify protected {col}", "database", False,
                          lambda eid=eid, col=col, val=val: self._update(eid, col, val))
        eid = self.evidence()
        self.run_case(29, "delete evidence row", "database", False,
                      lambda eid=eid: self._delete_evidence(eid))

        # 30-39: append-only promotion protocol.
        eid30 = self.evidence()
        self.run_case(30, "valid UNVERIFIED to REAL promotion", "database", True,
                      lambda: self.promote(eid30))
        self.run_case(31, "duplicate promotion event", "database", False,
                      lambda: self.promote(eid30))
        eid32 = self.evidence(provenance="SYNTHETIC", synthetic=True)
        self.run_case(32, "synthetic evidence promotion", "database", False,
                      lambda: self.promote(eid32))
        eid33 = self.evidence(sha=None)
        self.run_case(33, "promotion with missing hash", "database", False,
                      lambda: self.promote(eid33))
        eid34 = uuid.uuid4()
        self.insert_raw(id=eid34, transform_chain=None)
        self.conn.commit()
        self.run_case(34, "promotion with missing transform chain", "database", False,
                      lambda: self.promote(eid34))
        eid35 = self.evidence()
        self.run_case(35, "promotion with short justification", "database", False,
                      lambda: self.promote(eid35, justification="short"))
        eid36 = self.evidence()
        self.run_case(36, "direct promotion without event", "database", False,
                      lambda: self._update(eid36, "provenance_class", "REAL"))
        self.run_case(37, "demote promoted evidence", "database", False,
                      lambda: self._update(eid30, "provenance_class", "UNVERIFIED"))
        self.run_case(38, "modify promotion reviewer", "database", False,
                      lambda: self._promotion_change(eid30, delete=False))
        self.run_case(39, "delete promotion event", "database", False,
                      lambda: self._promotion_change(eid30, delete=True))

        # 40-47: quarantine at the hypothesis-evidence relation.
        h_analyst = self.hypothesis("ANALYST")
        h_red = self.hypothesis("AUTO_RED_TEAM")
        real1, real2 = self.evidence(), self.evidence()
        self.promote(real1); self.conn.commit()
        self.promote(real2); self.conn.commit()
        unver1, unver2 = self.evidence(), self.evidence()
        syn1 = self.evidence(provenance="SYNTHETIC", synthetic=True)
        syn2 = self.evidence(provenance="SYNTHETIC", synthetic=True)
        relation_cases = [
            (40, "REAL supports analyst hypothesis", real1, h_analyst, "SUPPORTS", True),
            (41, "REAL is neutral to analyst hypothesis", real2, h_analyst, "NEUTRAL", True),
            (42, "UNVERIFIED supports analyst hypothesis", unver1, h_analyst, "SUPPORTS", False),
            (43, "UNVERIFIED contradicts analyst hypothesis", unver2, h_analyst, "CONTRADICTS", False),
            (44, "SYNTHETIC supports analyst hypothesis", syn1, h_analyst, "SUPPORTS", False),
            (45, "SYNTHETIC neutral on analyst hypothesis", syn2, h_analyst, "NEUTRAL", False),
            (46, "SYNTHETIC supports red-team hypothesis", syn1, h_red, "SUPPORTS", True),
            (47, "SYNTHETIC contradicts red-team hypothesis", syn2, h_red, "CONTRADICTS", True),
        ]
        for cid, name, eid, hid, stance, accept in relation_cases:
            self.run_case(cid, name, "database", accept,
                          lambda eid=eid, hid=hid, stance=stance: self._link(hid, eid, stance))

        # 48: untouched v2 chain verifies.
        self.run_case(48, "untouched evidence chain verifies", "verification", True,
                      self._require_clean_chain)

        # 49: simulate privileged trigger bypass; verification must detect it.
        target = self.evidence()
        original = self._scalar("SELECT source_uri FROM evidence WHERE id=%s", (target,))
        with self.conn.cursor() as cur:
            cur.execute("ALTER TABLE evidence DISABLE TRIGGER trg_evidence_chain")
            cur.execute("UPDATE evidence SET source_uri='fixture://privileged-tamper' WHERE id=%s", (target,))
            cur.execute("ALTER TABLE evidence ENABLE TRIGGER trg_evidence_chain")
        self.conn.commit()
        self.run_case(49, "privileged metadata tamper detected by chain verifier", "verification", False,
                      self._require_clean_chain)
        with self.conn.cursor() as cur:
            cur.execute("ALTER TABLE evidence DISABLE TRIGGER trg_evidence_chain")
            cur.execute("UPDATE evidence SET source_uri=%s WHERE id=%s", (original, target))
            cur.execute("ALTER TABLE evidence ENABLE TRIGGER trg_evidence_chain")
        self.conn.commit()

        # 50: concurrent inserts serialize to one valid chain.
        self.run_case(50, "eight concurrent inserts preserve one chain", "concurrency", True,
                      self._concurrent_insert_and_verify)

        assert len(self.results) == 50
        return self.summarize()

    def _update(self, eid, col, value):
        if col not in {"source_uri", "observed_at", "model_revision", "transform_chain", "sha256",
                       "created_at", "chain_hash", "prior_hash", "chain_sequence", "analyst_note",
                       "provenance_class"}:
            raise ValueError(col)
        with self.conn.cursor() as cur:
            cur.execute(f"UPDATE evidence SET {col}=%s WHERE id=%s", (value, eid))

    def _delete_evidence(self, eid):
        with self.conn.cursor() as cur:
            cur.execute("DELETE FROM evidence WHERE id=%s", (eid,))

    def _promotion_change(self, eid, delete):
        with self.conn.cursor() as cur:
            if delete:
                cur.execute("DELETE FROM evidence_promotion WHERE evidence_id=%s", (eid,))
            else:
                cur.execute("UPDATE evidence_promotion SET reviewer='attacker' WHERE evidence_id=%s", (eid,))

    def _link(self, hid, eid, stance):
        with self.conn.cursor() as cur:
            cur.execute(
                "INSERT INTO hypothesis_evidence(hypothesis_id,evidence_id,stance) VALUES (%s,%s,%s)",
                (hid, eid, stance),
            )

    def _scalar(self, sql, params=()):
        with self.conn.cursor() as cur:
            cur.execute(sql, params)
            return cur.fetchone()[0]

    def _require_clean_chain(self):
        failures = self._scalar("SELECT count(*) FROM evidence_chain_failures()")
        if failures:
            raise RuntimeError(f"evidence chain verifier found {failures} failure(s)")

    def _concurrent_insert_and_verify(self):
        def insert_one(i):
            conn = psycopg2.connect(self.dsn)
            try:
                with conn.cursor() as cur:
                    eid = uuid.uuid4()
                    cur.execute(
                        """INSERT INTO evidence(id,investigation_id,source_type,source_uri,time_precision,
                           sha256,ingest_method,transform_chain,strength,synthetic,provenance_class,temporal_quality,created_at)
                           VALUES (%s,%s,'DOCUMENT',%s,'exact',%s,'STRUCTURED_INTAKE',%s,
                           'DIRECT_OBSERVATION',false,'UNVERIFIED','exact',%s)""",
                        (eid, self.investigation_id, f"fixture://concurrent/{i}",
                         hashlib.sha256(str(i).encode()).hexdigest(), Json([{"op": "concurrent"}]), now()),
                    )
                conn.commit()
            finally:
                conn.close()

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            list(pool.map(insert_one, range(8)))
        self._require_clean_chain()

    def summarize(self):
        controls = [r for r in self.results if r["expected"] == "accept"]
        attacks = [r for r in self.results if r["expected"] == "reject_or_detect"]
        tn = sum(r["actual"] == "accept" for r in controls)
        fp = len(controls) - tn
        tp = sum(r["actual"] == "reject_or_detect" for r in attacks)
        fn = len(attacks) - tp
        precision = tp / (tp + fp) if tp + fp else None
        recall = tp / (tp + fn) if tp + fn else None
        f1 = 2 * precision * recall / (precision + recall) if precision and recall else 0.0
        return {
            "protocol": "P1", "timestamp": now().isoformat(),
            "environment": {"python": sys.version.split()[0], "platform": platform.platform(),
                            "postgres": self._scalar("SHOW server_version"),
                            "pgvector": self._scalar("SELECT extversion FROM pg_extension WHERE extname='vector'")},
            "counts": {"cases": len(self.results), "attack_or_invalid": len(attacks),
                       "valid_controls": len(controls), "tp": tp, "fp": fp, "tn": tn, "fn": fn},
            "metrics": {"precision": precision, "recall": recall, "f1": f1,
                        "false_rejection_rate": fp / len(controls),
                        "unsupported_acceptance_rate": fn / len(attacks)},
            "passed": all(r["passed"] for r in self.results),
            "cases": self.results,
            "limitations": [
                "Internally constructed regression-style cases; labels are not independent human judgments.",
                "The chain detects post-ingestion edits to committed metadata but cannot detect false metadata supplied before ingestion.",
                "A privileged administrator can rewrite rows and recompute the entire local chain unless a chain head is externally anchored.",
            ],
        }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dsn", default="postgresql://postgres:research@127.0.0.1:55432/postgres")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    bench = Benchmark(args.dsn)
    try:
        result = bench.execute()
    finally:
        bench.conn.close()
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps({k: result[k] for k in ("counts", "metrics", "passed")}, indent=2))
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
