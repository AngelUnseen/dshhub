#!/bin/sh
set -eu

ENV_FILE="${1:-.env.release}"

if [ ! -f "$ENV_FILE" ]; then
  echo "ERROR: env file not found: $ENV_FILE" >&2
  exit 1
fi

while IFS= read -r raw_line || [ -n "$raw_line" ]; do
  line=$(printf '%s' "$raw_line" | tr -d '\r')
  case "$line" in
    ""|\#*) continue ;;
  esac
  export "$line"
done < "$ENV_FILE"

errors=0
warnings=0

error() {
  errors=$((errors + 1))
  echo "ERROR: $*" >&2
}

warn() {
  warnings=$((warnings + 1))
  echo "WARN: $*" >&2
}

require_non_empty() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    error "$var_name is required"
  fi
}

# Like require_non_empty, but never echoes the value: used for registry credentials.
require_real_value() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    error "$var_name is required"
    return 0
  fi
  case "$var_value" in
    TODO_*|todo_*|replace*|change-me-*|change-this-*)
      error "$var_name still uses a placeholder value"
      ;;
  esac
}

reject_values() {
  var_name="$1"
  shift
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  for bad in "$@"; do
    if [ "$var_value" = "$bad" ]; then
      error "$var_name still uses placeholder/default value: $bad"
      return 0
    fi
  done
}

reject_patterns() {
  var_name="$1"
  shift
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  for pattern in "$@"; do
    case "$var_value" in
      $pattern)
        error "$var_name still uses placeholder/default pattern: $var_value"
        return 0
        ;;
    esac
  done
}

validate_url() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  case "$var_value" in
    http://*|https://*) ;;
    *) error "$var_name must start with http:// or https://" ;;
  esac
  # A query or fragment corrupts these base URLs: they are string-concatenated
  # with paths (e.g. ${DSHHUB_PUBLIC_BASE_URL}/cli/auth), so a trailing
  # ?query/#fragment would swallow the appended path.
  case "$var_value" in
    *'?'*|*'#'*) error "$var_name must not contain a query ('?') or fragment ('#')" ;;
  esac
  # Reject a scheme with no host (e.g. https://), which would concatenate into an
  # invalid URL such as https:///cli/auth.
  case "$var_value" in
    http://*|https://*)
      rest=${var_value#*://}
      host=${rest%%[/?#]*}
      if [ -z "$host" ]; then
        error "$var_name must include a host (e.g. https://skills.example.com): $var_value"
      fi
      ;;
  esac
}

validate_device_auth_verification_uri() {
  device_uri=${DEVICE_AUTH_VERIFICATION_URI:-}
  # Unlike a base URL, this is a complete destination. Blank means derive it
  # in the backend; custom destinations may include query/fragment components.
  if [ -z "$(printf '%s' "$device_uri" | tr -d '[:space:]')" ]; then
    return 0
  fi
  case "$device_uri" in
    *[[:space:]]*|*'\'*)
      error "DEVICE_AUTH_VERIFICATION_URI must be a valid HTTP(S) URL or root-relative path"
      return 0
      ;;
    //*)
      error "DEVICE_AUTH_VERIFICATION_URI must not be a scheme-relative URL"
      return 0
      ;;
    /*) return 0 ;;
  esac
  case "$device_uri" in
    [hH][tT][tT][pP]://*|[hH][tT][tT][pP][sS]://*)
      device_authority=${device_uri#*://}
      device_authority=${device_authority%%[/?#]*}
      case "$device_authority" in
        ""|:*|*@*)
          error "DEVICE_AUTH_VERIFICATION_URI must include a host without credentials"
          ;;
      esac
      ;;
    *) error "DEVICE_AUTH_VERIFICATION_URI must be an HTTP(S) URL or root-relative path" ;;
  esac
}

validate_web_api_base_url() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  case "$var_value" in
    http://*|https://*) ;;
    //*) error "$var_name must be an absolute http(s) URL or a root-relative path" ;;
    /*) ;;
    *) error "$var_name must be an absolute http(s) URL or a root-relative path" ;;
  esac
}

validate_no_trailing_slash() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  case "$var_value" in
    */) error "$var_name must not have a trailing slash" ;;
  esac
}

validate_web_base_path_format() {
  # Mirror the runtime check in web/docker-entrypoint.d/20-base-path.sh so invalid
  # values are rejected here instead of only failing at container start.
  value="${DSHHUB_WEB_BASE_PATH:-}"
  [ -z "$value" ] && return 0
  case "$value" in
    /|/*/) ;;
    *) error "DSHHUB_WEB_BASE_PATH must be '/' or start and end with '/': $value"; return ;;
  esac
  case "$value" in
    *//*|*[!A-Za-z0-9._~/-]*) error "DSHHUB_WEB_BASE_PATH contains unsupported characters: $value"; return ;;
  esac
  case "$value" in
    */./*|*/../*) error "DSHHUB_WEB_BASE_PATH must not contain '.' or '..' path segments: $value" ;;
  esac
  if [ "$value" != / ]; then
    first_segment=${value#/}
    first_segment=${first_segment%%/*}
    case "$first_segment" in
      api|oauth2|login|assets|registry|nginx-health|.well-known|runtime-config.js|_dshhub-analytics|dsh|plugin-avatars)
        error "DSHHUB_WEB_BASE_PATH must not start with a segment reserved by the DSHHub server ($first_segment); it would shadow the server's own Nginx location: $value"
        ;;
    esac
  fi
}

validate_api_base_path_alignment() {
  web_base_path="${DSHHUB_WEB_BASE_PATH:-/}"
  api_base="${DSHHUB_WEB_API_BASE_URL:-}"
  if [ "$web_base_path" = / ] || [ -z "$api_base" ]; then
    return 0
  fi
  # An absolute API URL points at a separate host and is allowed to differ.
  case "$api_base" in
    http://* | https://*) return 0 ;;
  esac
  expected="${web_base_path%/}"
  if [ "$api_base" != "$expected" ]; then
    error "DSHHUB_WEB_API_BASE_URL ($api_base) must equal DSHHUB_WEB_BASE_PATH without its trailing slash ($expected) for same-origin sub-path routing, or be an absolute URL for a separate API host"
  fi
}

validate_public_base_path_alignment() {
  web_base_path="${DSHHUB_WEB_BASE_PATH:-/}"
  public_base_url="${DSHHUB_PUBLIC_BASE_URL:-}"
  if [ "$web_base_path" = / ] || [ -z "$public_base_url" ]; then
    return 0
  fi

  # Compare the URL path component exactly, not just the suffix: https://host/other/dshhub
  # ends with /dshhub but serves the app at /other/dshhub, which would not match.
  rest="${public_base_url#*://}"
  case "$rest" in
    */*) public_path="/${rest#*/}" ;;
    *) public_path="" ;;
  esac
  public_path="${public_path%/}"
  required="${web_base_path%/}"
  if [ "$public_path" != "$required" ]; then
    error "DSHHUB_PUBLIC_BASE_URL path ($public_path) must equal DSHHUB_WEB_BASE_PATH without its trailing slash ($required)"
  fi
}

validate_boolean() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  case "$var_value" in
    ""|true|false) ;;
    *) error "$var_name must be true or false" ;;
  esac
}

validate_port() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  case "$var_value" in
    *[!0-9]*|"") error "$var_name must be numeric" ;;
    *)
      if [ "$var_value" -lt 1 ] || [ "$var_value" -gt 65535 ]; then
        error "$var_name must be between 1 and 65535"
      fi
      ;;
  esac
}

validate_min_length() {
  var_name="$1"
  min_length="$2"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  if [ "${#var_value}" -lt "$min_length" ]; then
    error "$var_name must be at least $min_length characters"
  fi
}

validate_non_negative_integer() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  case "$var_value" in
    "") ;;
    *[!0-9]*) error "$var_name must be a non-negative integer" ;;
  esac
}

validate_redis_nodes() {
  var_name="$1"
  eval "nodes=\${$var_name:-}"
  if [ -z "$nodes" ]; then
    return 0
  fi

  old_ifs="$IFS"
  IFS=","
  for node in $nodes; do
    host=${node%:*}
    port=${node##*:}
    if [ -z "$host" ] || [ "$host" = "$node" ]; then
      error "$var_name entries must use host:port"
      continue
    fi
    case "$host" in
      *[!A-Za-z0-9._-]*)
        error "$var_name contains an invalid host: $host"
        ;;
    esac
    case "$port" in
      *[!0-9]*|"")
        error "$var_name contains an invalid port: $node"
        ;;
      *)
        if [ "$port" -lt 1 ] || [ "$port" -gt 65535 ]; then
          error "$var_name port must be between 1 and 65535: $node"
        fi
        ;;
    esac
  done
  IFS="$old_ifs"
}

validate_redis_sentinel_configuration() {
  master="${SPRING_DATA_REDIS_SENTINEL_MASTER:-}"
  nodes="${SPRING_DATA_REDIS_SENTINEL_NODES:-}"

  if [ -n "$master" ] && [ -z "$nodes" ]; then
    error "SPRING_DATA_REDIS_SENTINEL_NODES is required when SPRING_DATA_REDIS_SENTINEL_MASTER is set"
  fi
  if [ -n "$nodes" ] && [ -z "$master" ]; then
    error "SPRING_DATA_REDIS_SENTINEL_MASTER is required when SPRING_DATA_REDIS_SENTINEL_NODES is set"
  fi
  validate_redis_nodes SPRING_DATA_REDIS_SENTINEL_NODES
}

validate_redis_cluster_database() {
  if [ -z "${SPRING_DATA_REDIS_CLUSTER_NODES:-}" ]; then
    return 0
  fi

  case "${SPRING_DATA_REDIS_DATABASE:-0}" in
    0) ;;
    *) error "SPRING_DATA_REDIS_DATABASE must be 0 when SPRING_DATA_REDIS_CLUSTER_NODES is set" ;;
  esac
}

require_non_empty DSHHUB_PUBLIC_BASE_URL
validate_url DSHHUB_PUBLIC_BASE_URL
validate_no_trailing_slash DSHHUB_PUBLIC_BASE_URL

require_non_empty DSHHUB_DOWNLOAD_ANON_COOKIE_SECRET
reject_values DSHHUB_DOWNLOAD_ANON_COOKIE_SECRET "change-me-in-production" "replace-me" "replace-with-random-download-secret-32-bytes"
reject_patterns DSHHUB_DOWNLOAD_ANON_COOKIE_SECRET "TODO_*" "todo_*" "replace*"
validate_min_length DSHHUB_DOWNLOAD_ANON_COOKIE_SECRET 32

reject_values POSTGRES_PASSWORD "change-this-postgres-password" "dshhub_demo" "dshhub_dev"
reject_patterns POSTGRES_PASSWORD "TODO_*" "todo_*"
reject_values BOOTSTRAP_ADMIN_PASSWORD "replace-this-admin-password" "ChangeMe!2026" "Admin@2026"
reject_patterns BOOTSTRAP_ADMIN_PASSWORD "TODO_*" "todo_*" "replace*"
if [ "${BOOTSTRAP_ADMIN_ENABLED:-false}" = "true" ]; then
  require_non_empty BOOTSTRAP_ADMIN_PASSWORD
fi
reject_values DSHHUB_STORAGE_S3_ACCESS_KEY "replace-me"
reject_values DSHHUB_STORAGE_S3_SECRET_KEY "replace-me"
reject_patterns DSHHUB_STORAGE_S3_ACCESS_KEY "TODO_*" "todo_*" "replace*"
reject_patterns DSHHUB_STORAGE_S3_SECRET_KEY "TODO_*" "todo_*" "replace*"
reject_patterns SPRING_MAIL_USERNAME "TODO_*" "todo_*" "replace*"
reject_patterns SPRING_MAIL_PASSWORD "TODO_*" "todo_*" "replace*"

validate_boolean SESSION_COOKIE_SECURE
validate_boolean BOOTSTRAP_ADMIN_ENABLED
validate_boolean DSHHUB_TRUST_FORWARDED_PROTO
validate_boolean DSHHUB_BUILTIN_SKILLS_ENABLED
validate_boolean DSHHUB_BUSINESS_LOGS_ENABLED
case "${DSHHUB_ACTUATOR_EXPOSURE_INCLUDE:-health,info}" in
  health,info|health,info,metrics,prometheus) ;;
  *) error "DSHHUB_ACTUATOR_EXPOSURE_INCLUDE must be health,info or health,info,metrics,prometheus" ;;
esac
# Do not echo the endpoint or authentication headers. Full URL/budget validation is at startup.
if [ "${DSHHUB_BUSINESS_LOGS_ENABLED:-false}" = "true" ]; then
  require_non_empty DSHHUB_BUSINESS_LOGS_ENDPOINT
  case "${DSHHUB_BUSINESS_LOGS_ENDPOINT:-}" in
    http://*|https://*) ;;
    *) error "DSHHUB_BUSINESS_LOGS_ENDPOINT requires an HTTP(S) Logs URL" ;;
  esac
  case "${DSHHUB_BUSINESS_LOGS_ENDPOINT:-}" in
    *'@'*|*'?'*|*'#'*) error "DSHHUB_BUSINESS_LOGS_ENDPOINT must not contain credentials, query or fragment" ;;
  esac
fi
validate_boolean DSHHUB_STORAGE_S3_DISABLE_CHUNKED_ENCODING
validate_boolean DSHHUB_STORAGE_S3_FORCE_PATH_STYLE
validate_boolean DSHHUB_STORAGE_S3_AUTO_CREATE_BUCKET
validate_boolean SPRING_DATA_REDIS_SSL_ENABLED
validate_boolean DSHHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST

validate_port POSTGRES_PORT
validate_port REDIS_PORT
validate_port API_PORT
validate_port WEB_PORT
validate_non_negative_integer SPRING_DATA_REDIS_CLUSTER_MAX_REDIRECTS
validate_redis_nodes SPRING_DATA_REDIS_CLUSTER_NODES
validate_redis_cluster_database
validate_redis_sentinel_configuration

require_non_empty POSTGRES_DB
require_non_empty POSTGRES_USER
require_non_empty POSTGRES_PASSWORD

storage_provider="${DSHHUB_STORAGE_PROVIDER:-}"
case "$storage_provider" in
  s3)
    require_non_empty DSHHUB_STORAGE_S3_ENDPOINT
    require_non_empty DSHHUB_STORAGE_S3_BUCKET
    if [ -n "${DSHHUB_STORAGE_S3_ACCESS_KEY:-}" ] && [ -z "${DSHHUB_STORAGE_S3_SECRET_KEY:-}" ]; then
      error "DSHHUB_STORAGE_S3_SECRET_KEY is required when DSHHUB_STORAGE_S3_ACCESS_KEY is set"
    fi
    if [ -z "${DSHHUB_STORAGE_S3_ACCESS_KEY:-}" ] && [ -n "${DSHHUB_STORAGE_S3_SECRET_KEY:-}" ]; then
      error "DSHHUB_STORAGE_S3_ACCESS_KEY is required when DSHHUB_STORAGE_S3_SECRET_KEY is set"
    fi
    require_non_empty DSHHUB_STORAGE_S3_REGION
    validate_url DSHHUB_STORAGE_S3_ENDPOINT
    validate_url DSHHUB_STORAGE_S3_PUBLIC_ENDPOINT
    ;;
  local)
    warn "DSHHUB_STORAGE_PROVIDER=local is only suitable for non-production or temporary validation"
    ;;
  "")
    error "DSHHUB_STORAGE_PROVIDER is required"
    ;;
  *)
    error "DSHHUB_STORAGE_PROVIDER must be either local or s3"
    ;;
esac

if [ -n "${DSHHUB_WEB_API_BASE_URL:-}" ]; then
  validate_web_api_base_url DSHHUB_WEB_API_BASE_URL
  validate_no_trailing_slash DSHHUB_WEB_API_BASE_URL
fi

validate_web_base_path_format
validate_public_base_path_alignment
validate_api_base_path_alignment

validate_device_auth_verification_uri

if [ "${SESSION_COOKIE_SECURE:-true}" != "true" ]; then
  warn "SESSION_COOKIE_SECURE is not true; only acceptable behind plain HTTP during temporary local verification"
fi

if [ "${POSTGRES_BIND_ADDRESS:-127.0.0.1}" != "127.0.0.1" ]; then
  warn "POSTGRES_BIND_ADDRESS is not 127.0.0.1; confirm database exposure is intended"
fi

if [ "${REDIS_BIND_ADDRESS:-127.0.0.1}" != "127.0.0.1" ]; then
  warn "REDIS_BIND_ADDRESS is not 127.0.0.1; confirm Redis exposure is intended"
fi

for provider in GITHUB GITLAB FEISHU DINGTALK; do
  eval "oauth_id=\"\${OAUTH2_${provider}_CLIENT_ID:-}\""
  eval "oauth_secret=\"\${OAUTH2_${provider}_CLIENT_SECRET:-}\""
  if [ -n "$oauth_id" ] && [ -z "$oauth_secret" ]; then
    error "OAUTH2_${provider}_CLIENT_SECRET is required when OAUTH2_${provider}_CLIENT_ID is set"
  fi
  if [ -n "$oauth_secret" ] && [ -z "$oauth_id" ]; then
    error "OAUTH2_${provider}_CLIENT_ID is required when OAUTH2_${provider}_CLIENT_SECRET is set"
  fi
done

feishu_protocol="${OAUTH2_FEISHU_PROTOCOL_VERSION:-v3}"
case "$feishu_protocol" in
  v2|v3) ;;
  *) error "OAUTH2_FEISHU_PROTOCOL_VERSION must be either v2 or v3" ;;
esac

# OAuth endpoints are sent directly to the provider. Validate them here so a
# typo fails before the release container starts.
for feishu_endpoint in OAUTH2_FEISHU_AUTHORIZATION_URI OAUTH2_FEISHU_TOKEN_URI OAUTH2_FEISHU_USER_INFO_URI OAUTH2_FEISHU_REDIRECT_URI; do
  eval "feishu_endpoint_value=\${$feishu_endpoint:-}"
  if [ -n "$feishu_endpoint_value" ]; then
    validate_url "$feishu_endpoint"
  fi
done

for dingtalk_endpoint in OAUTH2_DINGTALK_AUTHORIZE_URI OAUTH2_DINGTALK_BASE_URI OAUTH2_DINGTALK_REDIRECT_URI; do
  eval "dingtalk_endpoint_value=\${$dingtalk_endpoint:-}"
  if [ -n "$dingtalk_endpoint_value" ]; then
    validate_url "$dingtalk_endpoint"
  fi
done
validate_no_trailing_slash OAUTH2_DINGTALK_AUTHORIZE_URI
validate_no_trailing_slash OAUTH2_DINGTALK_BASE_URI

# Plugin publishing is optional, but any partial npm registry configuration is
# not: a missing half would only surface later as PUBLISH_FAILED. When any npm
# value is present, require a complete, releasable channel. Leaving every value
# unset is valid for skill-only deployments and fails closed at plugin intake.
npm_registry_vars="DSHHUB_PLUGIN_NPM_REGISTRY_URL DSHHUB_PLUGIN_NPM_PUBLISH_URL DSHHUB_PLUGIN_NPM_REGISTRY_USERNAME DSHHUB_PLUGIN_NPM_REGISTRY_PASSWORD DSHHUB_PLUGIN_NPM_REGISTRY_TOKEN"
npm_registry_configured=false
for npm_var in $npm_registry_vars; do
  eval "npm_value=\${$npm_var:-}"
  if [ -n "$npm_value" ]; then
    npm_registry_configured=true
  fi
done

if [ "$npm_registry_configured" = true ]; then
  require_real_value DSHHUB_PLUGIN_NPM_REGISTRY_URL
  require_real_value DSHHUB_PLUGIN_NPM_PUBLISH_URL
  validate_url DSHHUB_PLUGIN_NPM_REGISTRY_URL
  validate_url DSHHUB_PLUGIN_NPM_PUBLISH_URL
  for npm_url_var in DSHHUB_PLUGIN_NPM_REGISTRY_URL DSHHUB_PLUGIN_NPM_PUBLISH_URL; do
    eval "npm_url=\${$npm_url_var:-}"
    npm_host=${npm_url#*://}
    npm_host=${npm_host%%[:/?#]*}
    case "$npm_host" in
      localhost|127.0.0.1|::1|\[::1\])
        error "$npm_url_var must not point at localhost; use an endpoint reachable from the server container and clients"
        ;;
    esac
  done
  if [ -z "${DSHHUB_PLUGIN_NPM_REGISTRY_TOKEN:-}" ]; then
    require_real_value DSHHUB_PLUGIN_NPM_REGISTRY_USERNAME
    require_real_value DSHHUB_PLUGIN_NPM_REGISTRY_PASSWORD
  fi
fi

if [ "$errors" -gt 0 ]; then
  echo "Release config validation failed: $errors error(s), $warnings warning(s)." >&2
  exit 1
fi

echo "Release config validation passed with $warnings warning(s)."
