#!/usr/bin/env bash
# Verify a plugin index with the pinned DSH validator (design §8.5).
#
# Two entry points:
#   1. PLUGIN_INDEX_FILE=<path>            validate that file directly (no storage needed)
#   2. PLUGIN_INDEX_STORAGE_DIR=<root>     resolve plugin-index/current.json → versioned object
#
# T01 finding: the pinned 0.2.3-alpha.3 tarball publishes a library entry point
# (parseMarketIndex) but no `bin`, so the design's `... validate <file>` form fails
# closed with "could not determine executable to run". We therefore call the library
# entry point ourselves via scripts/plugin-index-verify.mjs — same validator, same
# semantics, and the error carries a JSON path.
#
# ESM caveat: NODE_PATH does not affect `import` resolution, so the helper script must
# be copied next to the installed node_modules before running it.
#
# Usage:
#   PLUGIN_INDEX_FILE=path/to/index.json bash scripts/plugin-index-verify.sh
#   PLUGIN_INDEX_STORAGE_DIR=/path/to/storage bash scripts/plugin-index-verify.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
STORAGE_DIR="${PLUGIN_INDEX_STORAGE_DIR:-}"
INDEX_FILE="${PLUGIN_INDEX_FILE:-}"
VALIDATE_VERSION="${PLUGIN_INDEX_VALIDATE_VERSION:-0.2.3-alpha.3}"
SOURCE_URL="${PLUGIN_INDEX_SOURCE_URL:-https://hub.example.com/dsh/index.json}"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

if [[ -n "$INDEX_FILE" ]]; then
  if [[ ! -f "$INDEX_FILE" ]]; then
    echo "plugin-index-verify: PLUGIN_INDEX_FILE does not exist: $INDEX_FILE" >&2
    exit 2
  fi
  OBJECT="$INDEX_FILE"
  TARGET_LABEL="$INDEX_FILE"
else
  if [[ -z "$STORAGE_DIR" ]]; then
    echo "plugin-index-verify: set PLUGIN_INDEX_FILE or PLUGIN_INDEX_STORAGE_DIR" >&2
    exit 2
  fi
  if [[ ! -d "$STORAGE_DIR" ]]; then
    echo "plugin-index-verify: storage directory does not exist: $STORAGE_DIR" >&2
    exit 2
  fi

  POINTER="$STORAGE_DIR/plugin-index/current.json"
  if [[ ! -f "$POINTER" ]]; then
    echo "plugin-index-verify: missing pointer object $POINTER" >&2
    echo "plugin-index-verify: generate an index first (make plugin-index-fixture)" >&2
    exit 3
  fi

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
if not isinstance(pointer["key"], str) or not pointer["key"].startswith("plugin-index/v"):
    raise SystemExit("plugin-index-verify: pointer key is not a versioned index key")
print(pointer["key"])
PY
)"

  OBJECT="$STORAGE_DIR/$KEY"
  if [[ ! -f "$OBJECT" ]]; then
    echo "plugin-index-verify: current.json points to missing object: $OBJECT" >&2
    exit 4
  fi
  TARGET_LABEL="$KEY"
fi

echo "plugin-index-verify: validating $TARGET_LABEL with @deepseek-ai/dsh-plugin-market-index@$VALIDATE_VERSION"

# 依赖装到临时目录，再把手写入口拷到同一目录：ESM 按脚本所在目录向上找 node_modules。
npm install --prefix "$TMP_DIR" --no-save --no-audit --no-fund \
  "@deepseek-ai/dsh-plugin-market-index@${VALIDATE_VERSION}" >/dev/null
cp "$SCRIPT_DIR/plugin-index-verify.mjs" "$TMP_DIR/verify.mjs"
node "$TMP_DIR/verify.mjs" "$OBJECT" "$SOURCE_URL"
