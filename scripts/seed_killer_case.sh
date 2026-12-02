#!/bin/zsh
# Entry point retained for the fictional Meridian practice scenario.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
exec "$ROOT/scripts/seed_demo_investigation.sh" --scenario meridian "$@"
