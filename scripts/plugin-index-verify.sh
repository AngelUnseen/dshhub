#!/usr/bin/env bash
# Verify the currently published plugin index with the pinned DSH validator.
# Contract: design/backend/15 §8.5 (T01 scaffold; T06 supplies the fixture/storage path).
#
# CI may fetch the validator with npx; runtime code must never do so.
# T01 finding: the pinned 0.2.3-alpha.3 tarball publishes a library entry point
# (parseMarketIndex) but no `bin`, so the design's `... validate <file>` form
# fails closed with "could not determine executable to run". The command is kept
# verbatim here; resolving the CLI/protocol mismatch needs a design decision,
# not a local workaround.
# Usage:
#   PLUGIN_INDEX_STORAGE_DIR=/path/to/storage make plugin-index-verify
set -euo pipefail

STORAGE_DIR="${PLUGIN_INDEX_STORAGE_DIR:-}"
VALIDATE_VERSION="${PLUGIN_INDEX_VALIDATE_VERSION:-0.2.3-alpha.3}"

if [[ -z "$STORAGE_DIR" ]]; then
  echo "plugin-index-verify: PLUGIN_INDEX_STORAGE_DIR is required (local object-storage root)" >&2
  exit 2
fi
if [[ ! -d "$STORAGE_DIR" ]]; then
  echo "plugin-index-verify: storage directory does not exist: $STORAGE_DIR" >&2
  exit 2
fi

POINTER="$STORAGE_DIR/dsh/index/current.json"
if [[ ! -f "$POINTER" ]]; then
  echo "plugin-index-verify: missing pointer object $POINTER" >&2
  echo "plugin-index-verify: generate an index first (fixture is owned by T06)" >&2
  exit 3
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

KEY="$(python3 - "$POINTER" <<'PY'
import json
import sys

with open(sys.argv[1], "r", encoding="utf-8") as stream:
    pointer = json.load(stream)

required = ("format", "gen", "key", "sha256", "size", "builtAt", "previous")
missing = [field for field in required if field not in pointer]
if missing:
    raise SystemExit("plugin-index-verify: pointer missing fields: " + ",".join(missing))
if pointer["format"] != 1:
    raise SystemExit("plugin-index-verify: unsupported index format")
if not isinstance(pointer["key"], str) or not pointer["key"].startswith("dsh/index/v"):
    raise SystemExit("plugin-index-verify: pointer key is not a versioned index key")
print(pointer["key"])
PY
)"

OBJECT="$STORAGE_DIR/$KEY"
if [[ ! -f "$OBJECT" ]]; then
  echo "plugin-index-verify: current.json points to missing object: $OBJECT" >&2
  exit 4
fi

echo "plugin-index-verify: validating $KEY with @deepseek-ai/dsh-plugin-market-index@$VALIDATE_VERSION"
npx --yes "@deepseek-ai/dsh-plugin-market-index@${VALIDATE_VERSION}" validate "$OBJECT"
