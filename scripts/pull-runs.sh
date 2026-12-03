#!/usr/bin/env bash
# Copy every run off the phone and check the files.
# Usage: scripts/pull-runs.sh [dest-dir] [package]
#   dest-dir defaults to ./runs, package to pt.ulr.probe.debug
# Stop the run in the app first; a run without run_stop is reported as incomplete.
set -euo pipefail
DEST="${1:-runs}"
PKG="${2:-pt.ulr.probe.debug}"
SRC="/sdcard/Android/data/$PKG/files/runs"
HERE="$(cd "$(dirname "$0")" && pwd)"

adb get-state >/dev/null || { echo "No phone found: connect it and enable USB debugging." >&2; exit 1; }
if ! adb shell "test -d '$SRC'"; then
  echo "No runs on the phone yet ($SRC)." >&2
  exit 1
fi

mkdir -p "$DEST"
# adb pull copies the folder itself into DEST, giving DEST/runs/<run_id>/phone.jsonl; flatten it.
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
adb pull "$SRC" "$TMP" >/dev/null
cp -r "$TMP"/runs/. "$DEST"/
echo "Pulled $(find "$TMP/runs" -name phone.jsonl | wc -l) run(s) into $DEST"

python3 "$HERE/check_runs.py" "$DEST"
