#!/usr/bin/env bash
# Generates a minimal, contract-shaped plugin index in the local object store so that
# `/dsh/index.json` can be exercised without running a real rebuild (no PostgreSQL, no
# npm registry probing). Used for local debugging and by `make plugin-index-fixture`.
#
# Shape (design §8.3):
#   ${PLUGIN_INDEX_STORAGE_DIR}/plugin-index/v0000000001.json   first generation (immutable body)
#   ${PLUGIN_INDEX_STORAGE_DIR}/plugin-index/v0000000002.json   second generation (same body here)
#   ${PLUGIN_INDEX_STORAGE_DIR}/plugin-index/current.json       pointer with all 7 fields
#
# Two generations are written on purpose: `previous` only exists from the second generation
# onwards, so a single-generation fixture could never exercise the full 7-field pointer
# (`format, gen, key, sha256, size, builtAt, previous`) that the runtime switchPointer writes.
set -euo pipefail

STORAGE_DIR="${PLUGIN_INDEX_STORAGE_DIR:-${DSHHUB_STORAGE_LOCAL_BASE_PATH:-./.data/storage}}"
SITE_NAME="${PLUGIN_INDEX_FIXTURE_SITE_NAME:-DSHHub}"
PACKAGE_NAME="${PLUGIN_INDEX_FIXTURE_PACKAGE_NAME:-@team/demo-plugin}"
VERSION="${PLUGIN_INDEX_FIXTURE_VERSION:-1.0.0}"
PUBLIC_BASE_URL="${DSHHUB_PUBLIC_BASE_URL:-http://localhost:8080}"
WEB_BASE_PATH="${DSHHUB_WEB_BASE_PATH:-/}"
if [[ "$WEB_BASE_PATH" == "/" ]]; then
  WEB_BASE_PATH=""
else
  WEB_BASE_PATH="${WEB_BASE_PATH%/}"
fi

INDEX_DIR="$STORAGE_DIR/plugin-index"
GEN1_KEY="plugin-index/v0000000001.json"
GEN2_KEY="plugin-index/v0000000002.json"
GEN1_PATH="$STORAGE_DIR/$GEN1_KEY"
GEN2_PATH="$STORAGE_DIR/$GEN2_KEY"
POINTER_PATH="$INDEX_DIR/current.json"
BUILT_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
PUBLISHED_AT="$(date -u +%s)"
PLUGIN_KEY="$(printf '%s' "$PACKAGE_NAME" | sha1sum | cut -c1-16)"

mkdir -p "$INDEX_DIR"

body() {
  cat <<JSON
{
  "format": 1,
  "title": {
    "zh": "${SITE_NAME} 插件市场",
    "en": "${SITE_NAME} Plugin Market",
    "ko": "${SITE_NAME} 플러그인 마켓",
    "ru": "${SITE_NAME} Маркетплейс плагинов"
  },
  "metadata": {
    "categories": {
      "demo": { "title": { "zh": "示例", "en": "Demo" } }
    }
  },
  "plugins": [
    {
      "name": "${PACKAGE_NAME}",
      "title": { "zh": "示例插件", "en": "Demo Plugin" },
      "homepage": "${PUBLIC_BASE_URL}${WEB_BASE_PATH}/plugins/team/demo-plugin",
      "metadata": { "category": "demo" },
      "versions": [
        {
          "version": "${VERSION}",
          "publishTimestamp": ${PUBLISHED_AT},
          "source": {
            "type": "npm",
            "registry": "https://npm.example.com/repository/npm/"
          }
        }
      ]
    }
  ]
}
JSON
}

body >"$GEN1_PATH"
body >"$GEN2_PATH"

SHA256="$(sha256sum "$GEN2_PATH" | cut -d' ' -f1)"
SIZE="$(wc -c <"$GEN2_PATH" | tr -d '[:space:]')"

# Pointer fields in the frozen order: format, gen, key, sha256, size, builtAt, previous.
cat >"$POINTER_PATH" <<JSON
{
  "format": 1,
  "gen": 2,
  "key": "${GEN2_KEY}",
  "sha256": "${SHA256}",
  "size": ${SIZE},
  "builtAt": "${BUILT_AT}",
  "previous": "${GEN1_KEY}"
}
JSON

printf 'wrote %s\n' "$GEN1_PATH"
printf 'wrote %s\n' "$GEN2_PATH"
printf 'wrote %s\n' "$POINTER_PATH"
printf 'pluginKey(fixture, informational)=%s\n' "$PLUGIN_KEY"
