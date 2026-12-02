"""Deprecated ingestion entry point.

The project uses EuroSAT MS. Use ingest_eurosat.py so every embedding is
created with the same official Prithvi adapter and provenance metadata.
"""

import sys


def main() -> int:
    print(
        "ERROR: ingest_dataset.py is deprecated and disabled. "
        "Use ai-worker/ingest_eurosat.py for EuroSAT multispectral ingestion."
    )
    return 1


if __name__ == "__main__":
    sys.exit(main())
