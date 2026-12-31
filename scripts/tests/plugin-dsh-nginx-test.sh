#!/usr/bin/env bash
# Regression protection 2 (tasks.md T01 第 2 条 / T06): the plugin market index must be
# reachable at /dsh/** without disturbing the existing SPA fallback or the /api/ proxy.
#
# Why a static config test and not an nginx container test: the same assertions are about
# the *shape* of web/nginx.conf.template (location modifiers, absence of rewrites), which a
# container cannot tell you more precisely than the file itself — and it keeps the check
# runnable in environments without a Docker daemon.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TEMPLATE="$REPO_ROOT/web/nginx.conf.template"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

[[ -f "$TEMPLATE" ]] || fail "missing nginx template: $TEMPLATE"

# Extract a location block by its header line, up to the first closing brace at column 4.
block_of() {
  awk -v header="$1" '
    index($0, header) == 1 { inside = 1; print; next }
    inside && /^    }/ { print; exit }
    inside { print }
  ' "$TEMPLATE"
}

dsh_block="$(block_of '    location ^~ /dsh/ {')"
[[ -n "$dsh_block" ]] || fail "missing 'location ^~ /dsh/' block (the ^~ modifier is required)"

# 1) ^~ prefix match, so the SPA fallback (location /) can never answer /dsh/index.json with HTML.
grep -q 'proxy_pass \$dshhub_api_upstream;' <<<"$dsh_block" \
  || fail "/dsh/ block must proxy_pass to the API upstream"

# 2) The DSH protocol forbids redirects: no rewrite, no return 30x inside the block.
if grep -Eq '(^|[[:space:]])rewrite[[:space:]]' <<<"$dsh_block"; then
  fail "/dsh/ block must not contain a rewrite directive"
fi
if grep -Eq '(^|[[:space:]])return[[:space:]]+30[0-9]' <<<"$dsh_block"; then
  fail "/dsh/ block must not return a 3xx status"
fi

# 3) The index read path must be anonymous: no Cookie forwarding to the backend.
grep -q 'proxy_set_header Cookie "";' <<<"$dsh_block" \
  || fail "/dsh/ block must strip Cookie so the index read path stays anonymous"

# 3b) Public avatars use the same anonymous, no-redirect upstream contract.
avatar_block="$(block_of '    location ^~ /plugin-avatars/ {')"
[[ -n "$avatar_block" ]] || fail "missing 'location ^~ /plugin-avatars/' block (the ^~ modifier is required)"
grep -q 'proxy_pass \$dshhub_api_upstream;' <<<"$avatar_block" \
  || fail "/plugin-avatars/ block must proxy_pass to the API upstream"
grep -q 'proxy_set_header Cookie "";' <<<"$avatar_block" \
  || fail "/plugin-avatars/ block must strip Cookie so avatars stay anonymous"
if grep -Eq '(^|[[:space:]])return[[:space:]]+30[0-9]' <<<"$avatar_block"; then
  fail "/plugin-avatars/ block must not return a 3xx status"
fi

# 4) Existing SPA routes keep falling back to index.html.
root_block="$(block_of '    location / {')"
[[ -n "$root_block" ]] || fail "missing SPA fallback 'location / {'"
grep -q 'try_files \$uri \$uri/ /index.html;' <<<"$root_block" \
  || fail "SPA fallback must keep try_files \$uri \$uri/ /index.html"

# 5) No location may shadow /plugins or /dashboard/plugins: they are client-side routes
#    served by the SPA fallback, and a dedicated location would 404 them.
if grep -Eq '^[[:space:]]*location[[:space:]]+[=~^*[:space:]]*/(plugins|dashboard/plugins)' "$TEMPLATE"; then
  fail "/plugins and /dashboard/plugins must not have their own location block"
fi

# 6) The API proxy is unchanged.
api_block="$(block_of '    location /api/ {')"
[[ -n "$api_block" ]] || fail "missing 'location /api/ {' block"
grep -q 'proxy_pass \$dshhub_api_upstream;' <<<"$api_block" \
  || fail "/api/ block must keep proxying to the API upstream"

# 7) The base-path entrypoint must reserve 'dsh' so `DSHHUB_WEB_BASE_PATH=/dsh/` cannot emit a
#    duplicate `location ^~ /dsh/` (Nginx would refuse to start).
ENTRYPOINT="$REPO_ROOT/web/docker-entrypoint.d/20-base-path.sh"
[[ -f "$ENTRYPOINT" ]] || fail "missing base-path entrypoint: $ENTRYPOINT"
grep -q '|dsh|plugin-avatars)' "$ENTRYPOINT" || fail "base-path entrypoint must reject 'dsh' and 'plugin-avatars' as reserved first segments"

echo "plugin-dsh-nginx-test: OK"
