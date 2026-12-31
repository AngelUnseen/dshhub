#!/bin/sh
set -eu

# Substitute the build-time placeholder base with DSHHUB_WEB_BASE_PATH
# (must start and end with '/'; defaults to '/'), so one image can serve
# any sub-path via env. It also configures Nginx to strip that prefix before
# dispatching to the existing static-file and API locations.
#
# When the image was built with a fixed base (--build-arg VITE_BASE_PATH=/foo/),
# that value is recorded at build time and used as the default here, so the
# baked assets and the generated Nginx routing stay in sync without requiring
# the operator to repeat DSHHUB_WEB_BASE_PATH at runtime.
baked_base_path_file="${DSHHUB_WEB_BAKED_BASE_PATH_FILE:-/etc/dshhub/baked-base-path}"
baked_base_path=""
if [ -f "$baked_base_path_file" ]; then
  baked_base_path=$(cat "$baked_base_path_file")
fi

if [ -z "${DSHHUB_WEB_BASE_PATH:-}" ]; then
  # No runtime override (unset or empty): fall back to the fixed base baked at
  # build time, if any. This keeps the baked assets and generated routing in sync.
  DSHHUB_WEB_BASE_PATH="$baked_base_path"
elif [ -n "$baked_base_path" ] && [ "$DSHHUB_WEB_BASE_PATH" != "$baked_base_path" ]; then
  # A fixed-base image must not be served under a different runtime prefix: the
  # baked asset URLs would not match the generated Nginx routing. Fail loudly
  # instead of silently serving broken static assets.
  echo "DSHHUB_WEB_BASE_PATH ($DSHHUB_WEB_BASE_PATH) conflicts with the base path baked into this image ($baked_base_path); rebuild with a matching VITE_BASE_PATH or leave DSHHUB_WEB_BASE_PATH unset." >&2
  exit 1
fi
: "${DSHHUB_WEB_BASE_PATH:=/}"

case "$DSHHUB_WEB_BASE_PATH" in
  /|/*/) ;;
  *)
    echo "DSHHUB_WEB_BASE_PATH must be '/' or start and end with '/': $DSHHUB_WEB_BASE_PATH" >&2
    exit 1
    ;;
esac

case "$DSHHUB_WEB_BASE_PATH" in
  *//*|*[!A-Za-z0-9._~/-]*)
    echo "DSHHUB_WEB_BASE_PATH contains unsupported characters: $DSHHUB_WEB_BASE_PATH" >&2
    exit 1
    ;;
esac

# Reject '.'/'..' path segments: browsers and Nginx normalize them, so the baked
# asset URLs and the generated location would diverge. Mirrors the build-time
# check in web/base-path-config.ts.
case "$DSHHUB_WEB_BASE_PATH" in
  */./*|*/../*)
    echo "DSHHUB_WEB_BASE_PATH must not contain '.' or '..' path segments: $DSHHUB_WEB_BASE_PATH" >&2
    exit 1
    ;;
esac

# Reject base paths whose first segment is reserved by the server's own Nginx
# locations (/api/, /oauth2/, /login/, /assets/, /registry/, /nginx-health,
# /.well-known/, /runtime-config.js, /dsh/, /plugin-avatars/). Generating `location ^~ /api/`
# would shadow the real API route and take down the whole app. `dsh` and `plugin-avatars`
# are reserved because web/nginx.conf.template already declares those locations: a base
# path starting with either would emit a second, identical location and Nginx would refuse
# to start ("duplicate location"), i.e. the whole site goes down instead of one route.
# Kept in sync with web/base-path-config.ts, validate-release-config.sh and the
# Helm checks.
if [ "$DSHHUB_WEB_BASE_PATH" != / ]; then
  first_segment=${DSHHUB_WEB_BASE_PATH#/}
  first_segment=${first_segment%%/*}
  case "$first_segment" in
    api|oauth2|login|assets|registry|nginx-health|.well-known|runtime-config.js|_dshhub-analytics|dsh|plugin-avatars)
      echo "DSHHUB_WEB_BASE_PATH must not start with a segment reserved by the DSHHub server ($first_segment); it would shadow the server's own Nginx location: $DSHHUB_WEB_BASE_PATH" >&2
      exit 1
      ;;
  esac
fi

# A same-origin API base must match the base path, otherwise the front end requests
# /<other>/api/... which the sub-path routing cannot reach. Mirrors validate-release-config.sh.
# Absolute URLs (separate API host) are allowed to differ.
if [ "$DSHHUB_WEB_BASE_PATH" != / ] && [ -n "${DSHHUB_WEB_API_BASE_URL:-}" ]; then
  case "$DSHHUB_WEB_API_BASE_URL" in
    http://* | https://*) ;;
    *)
      if [ "$DSHHUB_WEB_API_BASE_URL" != "${DSHHUB_WEB_BASE_PATH%/}" ]; then
        echo "DSHHUB_WEB_API_BASE_URL ($DSHHUB_WEB_API_BASE_URL) must equal DSHHUB_WEB_BASE_PATH without its trailing slash (${DSHHUB_WEB_BASE_PATH%/}) for same-origin sub-path routing, or be an absolute URL for a separate API host" >&2
        exit 1
      fi
      ;;
  esac
fi

placeholder="/__DSHHUB_WEB_BASE_PATH__/"
root="${DSHHUB_WEB_ROOT:-/usr/share/nginx/html}"
routing_config="${DSHHUB_NGINX_BASE_PATH_CONFIG:-/etc/nginx/dshhub-base-path.conf}"

if [ "$DSHHUB_WEB_BASE_PATH" = / ]; then
  printf '%s\n' \
    '# No sub-path routing is required for root deployment.' \
    'set $dshhub_forwarded_prefix "";' \
    >"$routing_config"
else
  base_path_without_trailing_slash=${DSHHUB_WEB_BASE_PATH%/}
  printf 'set $dshhub_forwarded_prefix %s;\n\nlocation = %s {\n    absolute_redirect off;\n    return 301 %s/;\n}\n\nlocation ^~ %s {\n    rewrite ^%s(.*)$ /$1 last;\n}\n' \
    "$base_path_without_trailing_slash" \
    "$base_path_without_trailing_slash" \
    "$base_path_without_trailing_slash" \
    "$DSHHUB_WEB_BASE_PATH" \
    "$DSHHUB_WEB_BASE_PATH" \
    >"$routing_config"
fi

if ! grep -rlq "$placeholder" "$root" 2>/dev/null; then
  exit 0
fi

escaped=$(printf '%s' "$DSHHUB_WEB_BASE_PATH" | sed 's/[&/\]/\\&/g')

backup_suffix='.dshhub-base-path-backup'
find "$root" -type f \( -name '*.html' -o -name '*.js' -o -name '*.css' \) \
  -exec sed -i"$backup_suffix" "s#${placeholder}#${escaped}#g" {} +
find "$root" -type f -name "*${backup_suffix}" -delete
