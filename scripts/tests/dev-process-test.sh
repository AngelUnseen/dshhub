#!/usr/bin/env bash

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DEV_PROCESS="$REPO_ROOT/scripts/dev-process.sh"
TMP_DIR="$(mktemp -d)"
PID_FILE="$TMP_DIR/process.pid"
LOG_FILE="$TMP_DIR/process.log"

cleanup() {
  bash "$DEV_PROCESS" stop --pid-file "$PID_FILE" >/dev/null 2>&1 || true
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

echo "0" >"$PID_FILE"
if bash "$DEV_PROCESS" status --pid-file "$PID_FILE" >/dev/null 2>&1; then
  echo "expected PID 0 to be treated as not running" >&2
  exit 1
fi

if [[ -f "$PID_FILE" ]]; then
  echo "expected invalid PID file to be removed" >&2
  exit 1
fi

bash "$DEV_PROCESS" start \
  --pid-file "$PID_FILE" \
  --log-file "$LOG_FILE" \
  --cwd "$REPO_ROOT" \
  -- /bin/sh -lc 'sleep 30'

bash "$DEV_PROCESS" status --pid-file "$PID_FILE" >/dev/null

bash "$DEV_PROCESS" stop --pid-file "$PID_FILE"

if [[ -f "$PID_FILE" ]]; then
  echo "expected PID file to be removed after stop" >&2
  exit 1
fi

# A native child (java.exe, node.exe) outlives the wrapper that spawned it when
# only the wrapper PID is killed, so stop must terminate the whole tree.
CHILD_PID_FILE="$TMP_DIR/child.pid"
bash "$DEV_PROCESS" start \
  --pid-file "$PID_FILE" \
  --log-file "$LOG_FILE" \
  --cwd "$REPO_ROOT" \
  -- /bin/sh -lc "sleep 60 & echo \$! >'$CHILD_PID_FILE'; wait"

for _ in $(seq 1 50); do
  [[ -s "$CHILD_PID_FILE" ]] && break
  sleep 0.1
done
if [[ ! -s "$CHILD_PID_FILE" ]]; then
  echo "expected the wrapper to record its child PID" >&2
  exit 1
fi
CHILD_PID="$(cat "$CHILD_PID_FILE")"

bash "$DEV_PROCESS" stop --pid-file "$PID_FILE"

for _ in $(seq 1 50); do
  kill -0 "$CHILD_PID" 2>/dev/null || break
  sleep 0.1
done
if kill -0 "$CHILD_PID" 2>/dev/null; then
  echo "expected stop to terminate child process $CHILD_PID as well" >&2
  kill -9 "$CHILD_PID" 2>/dev/null || true
  exit 1
fi
