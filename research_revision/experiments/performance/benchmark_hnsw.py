#!/usr/bin/env python3
"""Load the corrected 500-vector corpus into an isolated DB and benchmark P6."""

from __future__ import annotations

import argparse
import json
import statistics
import time
import uuid
from pathlib import Path

import numpy as np
import psycopg2
from psycopg2.extras import execute_values


def pct(values, q):
    return float(np.percentile(np.asarray(values), q))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dsn", default="postgresql://postgres:research@localhost:55432/postgres")
    ap.add_argument("--cache", default="research_revision/results/raw/prithvi_eurosat_500.npz")
    ap.add_argument("--out", default="research_revision/results/raw/hnsw_benchmark.json")
    args = ap.parse_args()
    cache = np.load(args.cache)
    vectors = cache["embeddings"].astype(np.float32)
    spectral = cache["spectral"].astype(np.float32)
    if vectors.shape != (500, 768):
        raise RuntimeError(f"expected corrected 500x768 cache, got {vectors.shape}")

    conn = psycopg2.connect(args.dsn)
    conn.autocommit = True
    cur = conn.cursor()
    cur.execute("TRUNCATE tactical_terrain")
    rows = []
    ids = []
    for i, (vec, spec) in enumerate(zip(vectors, spectral)):
        rid = uuid.uuid5(uuid.NAMESPACE_URL, f"eurosat-corrected-500/{i}")
        ids.append(rid)
        rows.append((str(rid), f"deterministic-sample-{i:03d}.tif", float(spec[0]),
                     float(spec[1]), float(spec[2]), "[" + ",".join(map(str, vec.tolist())) + "]"))
    execute_values(cur, """
        INSERT INTO tactical_terrain
          (id, filename, ndvi, ndwi, brightness, embedding,
           embedding_model, embedding_version, embedding_dimension,
           model_revision, band_configuration)
        VALUES %s
    """, rows, template="(%s,%s,%s,%s,%s,%s::vector,'ibm-nasa-geospatial/Prithvi-EO-1.0-100M',"
                     "'1.1.0-s2-hls6-physical',768,'f3a9ea7a1723621b0aeceb4de993093704d712c5',"
                     "'B02,B03,B04,B8A,B11,B12')", page_size=50)
    cur.execute("ANALYZE tactical_terrain")

    rng = np.random.default_rng(20261008)
    query_idx = rng.choice(len(vectors), size=50, replace=False)
    query_vectors = ["[" + ",".join(map(str, vectors[i].tolist())) + "]" for i in query_idx]

    def run(mode, ef=None, warmup=False):
        if mode == "exact":
            cur.execute("SET enable_indexscan=off")
            cur.execute("SET enable_bitmapscan=off")
            cur.execute("SET enable_seqscan=on")
        else:
            cur.execute("SET enable_indexscan=on")
            cur.execute("SET enable_bitmapscan=on")
            cur.execute("SET enable_seqscan=off")
            cur.execute(f"SET hnsw.ef_search={int(ef)}")
        latencies, outputs = [], []
        sequence = list(range(10)) if warmup else list(range(50))
        for j in sequence:
            qpos = j % len(query_vectors)
            t0 = time.perf_counter()
            cur.execute("""
                SELECT id::text FROM tactical_terrain
                WHERE id <> %s AND embedding_version='1.1.0-s2-hls6-physical'
                ORDER BY embedding <=> %s::vector LIMIT 5
            """, (str(ids[query_idx[qpos]]), query_vectors[qpos]))
            got = [row[0] for row in cur.fetchall()]
            latencies.append((time.perf_counter() - t0) * 1000)
            outputs.append(got)
        return latencies, outputs

    run("exact", warmup=True)
    exact_ms, exact = run("exact")
    configs = []
    for ef in (16, 32, 64, 128):
        run("hnsw", ef=ef, warmup=True)
        ms, approximate = run("hnsw", ef=ef)
        recalls = [len(set(a) & set(e)) / 5.0 for a, e in zip(approximate, exact)]
        configs.append({
            "ef_search": ef,
            "recall_at_5_mean": round(statistics.mean(recalls), 4),
            "queries_with_exact_top5": sum(r == 1.0 for r in recalls),
            "n_queries": len(recalls),
            "latency_ms_p50": round(pct(ms, 50), 4),
            "latency_ms_p95": round(pct(ms, 95), 4),
        })
    cur.execute("SET enable_seqscan=off")
    cur.execute("SET hnsw.ef_search=64")
    cur.execute("EXPLAIN (FORMAT JSON) SELECT id FROM tactical_terrain "
                "ORDER BY embedding <=> %s::vector LIMIT 5", (query_vectors[0],))
    plan = cur.fetchone()[0]
    cur.execute("SELECT count(*), min(embedding_dimension), max(embedding_dimension), "
                "count(DISTINCT band_configuration) FROM tactical_terrain")
    row_count, min_dim, max_dim, contracts = cur.fetchone()
    result = {
        "protocol": "P6",
        "corpus": "corrected deterministic EuroSAT subset used in P4",
        "row_count": row_count,
        "embedding_dimensions": [min_dim, max_dim],
        "distinct_band_contracts": contracts,
        "warmups_per_configuration": 10,
        "measured_queries": 50,
        "exact": {"latency_ms_p50": round(pct(exact_ms, 50), 4),
                  "latency_ms_p95": round(pct(exact_ms, 95), 4)},
        "hnsw": configs,
        "representative_plan": plan,
        "limitations": [
            "The 500-row corpus is too small for a throughput or scaling claim.",
            "Measurements are local single-client PostgreSQL timings on one machine.",
            "Recall is overlap with exact top-5 for this fixed corrected corpus, not semantic relevance.",
        ],
    }
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps({k: result[k] for k in ["row_count", "exact", "hnsw"]}, indent=2))
    cur.close(); conn.close()


if __name__ == "__main__":
    main()
