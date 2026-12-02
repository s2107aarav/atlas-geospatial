#!/usr/bin/env python3
"""Verify the REAL evidence manifest and recompute its VEP/1 Merkle root."""
import argparse
import hashlib
import json
import re
import uuid
from pathlib import Path

from verify_replay import unique_object


def is_digest(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def merkle_root(leaves):
    level = [hashlib.sha256(leaf.encode()).digest() for leaf in sorted(leaves)]
    if not level:
        return hashlib.sha256(b"").hexdigest()
    while len(level) > 1:
        if len(level) % 2:
            level.append(level[-1])
        level = [hashlib.sha256(left + right).digest() for left, right in zip(level[::2], level[1::2])]
    return level[0].hex()


def verify_pack(pack, expected_root=None):
    if not isinstance(pack, dict) or pack.get("packVersion") != "vep/1":
        raise ValueError("unsupported pack version")
    rows = pack.get("realEvidence")
    if not isinstance(rows, list) or type(pack.get("leafCount")) is not int or pack["leafCount"] != len(rows):
        raise ValueError("leafCount must match the REAL evidence manifest")
    seen = set()
    leaves = []
    for row in rows:
        if not isinstance(row, dict) or row.get("provenance") != "REAL":
            raise ValueError("the manifest may contain only REAL evidence records")
        eid = row.get("id")
        if not isinstance(eid, str) or str(uuid.UUID(eid)) != eid or eid in seen:
            raise ValueError("evidence IDs must be distinct canonical UUIDs")
        if not is_digest(row.get("chain_hash")) or not is_digest(row.get("sha256")):
            raise ValueError(f"evidence {eid} needs two SHA-256 commitments")
        seen.add(eid)
        leaves.append(f"{row['chain_hash']}|{row['sha256']}|{eid}")
    root = merkle_root(leaves)
    if root != pack.get("merkleRoot"):
        raise ValueError("Merkle root mismatch")
    if expected_root is not None and root != expected_root:
        raise ValueError("Merkle root differs from the separately supplied root")
    return root


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path)
    parser.add_argument("--expected-root", help="independently recorded SHA-256 Merkle root")
    args = parser.parse_args()
    try:
        with args.pack.open(encoding="utf-8") as stream:
            pack = json.load(stream, object_pairs_hook=unique_object)
        root = verify_pack(pack, args.expected_root)
    except (OSError, ValueError, TypeError) as error:
        print(f"INVALID: {error}")
        return 1
    print(f"VALID: {root} ({pack['leafCount']} REAL evidence commitments)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
