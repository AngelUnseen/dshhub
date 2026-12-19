#!/usr/bin/env bash
# 幂等初始化 Nexus 3 的 npm 读写分离仓库与最小权限发布账号。
#
# 拓扑：
#   npm-hosted (hosted)  写入口：平台代发只 PUT 到这里；writePolicy=ALLOW_ONCE 禁止覆盖同版本
#   npm-proxy  (proxy)   代理公共 npm（默认 npmmirror，可用 NEXUS_NPM_PROXY_URL 覆盖）
#   npm-group  (group)   读入口：成员顺序 npm-hosted -> npm-proxy，安装/元数据/tarball 都走这里
#
# 必须环境变量：
#   NEXUS_ADMIN_PASSWORD 或 NEXUS_CONTAINER（从容器 /nexus-data/admin.password 读取初始密码）
# 可选环境变量：
#   NEXUS_URL            默认 http://localhost:8081
#   NEXUS_ADMIN_USER     默认 admin
#   NEXUS_NPM_PROXY_URL  默认 https://registry.npmmirror.com/
#   DSHHUB_PLUGIN_NPM_REGISTRY_USERNAME / DSHHUB_PLUGIN_NPM_REGISTRY_PASSWORD
#                        发布账号，默认 dshhub / dshhub_dev
#   NEXUS_NPM_HOSTED_REPO / NEXUS_NPM_PROXY_REPO / NEXUS_NPM_GROUP_REPO
#                        仓库名，默认 npm-hosted / npm-proxy / npm-group
set -euo pipefail

NEXUS_URL="${NEXUS_URL:-http://localhost:8081}"
NEXUS_URL="${NEXUS_URL%/}"
NEXUS_ADMIN_USER="${NEXUS_ADMIN_USER:-admin}"
NEXUS_ADMIN_PASSWORD="${NEXUS_ADMIN_PASSWORD:-}"
NEXUS_CONTAINER="${NEXUS_CONTAINER:-}"
NEXUS_NPM_PROXY_URL="${NEXUS_NPM_PROXY_URL:-https://registry.npmmirror.com/}"
NPM_USERNAME="${DSHHUB_PLUGIN_NPM_REGISTRY_USERNAME:-dshhub}"
NPM_PASSWORD="${DSHHUB_PLUGIN_NPM_REGISTRY_PASSWORD:-dshhub_dev}"
HOSTED_REPO="${NEXUS_NPM_HOSTED_REPO:-npm-hosted}"
PROXY_REPO="${NEXUS_NPM_PROXY_REPO:-npm-proxy}"
GROUP_REPO="${NEXUS_NPM_GROUP_REPO:-npm-group}"
PUBLISHER_ROLE="dshhub-npm-publisher"

log() { printf 'nexus-init: %s\n' "$*"; }
die() { printf 'nexus-init: %s\n' "$*" >&2; exit 1; }

if [ -z "$NEXUS_ADMIN_PASSWORD" ] && [ -n "$NEXUS_CONTAINER" ]; then
    NEXUS_ADMIN_PASSWORD="$(docker exec "$NEXUS_CONTAINER" sh -c \
        'cat /nexus-data/admin.password 2>/dev/null' 2>/dev/null | tr -d '\r\n' || true)"
fi
[ -n "$NEXUS_ADMIN_PASSWORD" ] || die \
    "admin password unavailable; set NEXUS_ADMIN_PASSWORD or NEXUS_CONTAINER (initial password lives in /nexus-data/admin.password)"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
RESP_FILE="$TMP_DIR/response.json"
HTTP_STATUS=000

# http METHOD PATH [JSON_BODY]
# 响应正文写入 RESP_FILE，状态码放入 HTTP_STATUS；网络失败记为 000。
http() {
    local method="$1" path="$2" body="${3:-}"
    local -a args=(
        -sS -o "$RESP_FILE" -w '%{http_code}'
        -u "${NEXUS_ADMIN_USER}:${NEXUS_ADMIN_PASSWORD}"
        -X "$method"
    )
    if [ -n "$body" ]; then
        args+=(-H 'Content-Type: application/json' -d "$body")
    fi
    HTTP_STATUS="$(curl "${args[@]}" "${NEXUS_URL}${path}" 2>/dev/null)" || HTTP_STATUS="000"
}

log "waiting for Nexus at ${NEXUS_URL} ..."
ready=0
for _ in $(seq 1 90); do
    code="$(curl -s -o /dev/null -w '%{http_code}' \
        "${NEXUS_URL}/service/rest/v1/status" 2>/dev/null || true)"
    if [ "$code" = "200" ]; then
        ready=1
        break
    fi
    sleep 2
done
[ "$ready" = "1" ] || die "Nexus did not become ready at ${NEXUS_URL}"

# 用需要鉴权的接口确认账号密码可用（status 可能允许匿名访问）。
http GET "/service/rest/v1/repositories"
[ "$HTTP_STATUS" = "200" ] || die "admin authentication failed (HTTP ${HTTP_STATUS}): check NEXUS_ADMIN_USER / NEXUS_ADMIN_PASSWORD"

# Nexus 3.77+ Community Edition 要求管理员先接受 EULA，否则所有上传/下载都返回 403
# （正文含 "End User License Agreement"）。GET 拿到 disclaimer 原文，把 accepted 改成 true 后原样 POST 回去。
ensure_eula_accepted() {
    http GET "/service/rest/v1/system/eula"
    if [ "$HTTP_STATUS" = "404" ]; then
        log "EULA endpoint not present on this Nexus version; skipping"
        return
    fi
    [ "$HTTP_STATUS" = "200" ] || die "failed to read EULA status (HTTP ${HTTP_STATUS}): $(cat "$RESP_FILE" 2>/dev/null || true)"
    cp "$RESP_FILE" "$TMP_DIR/eula.json"
    if grep -Eq '"accepted"[[:space:]]*:[[:space:]]*true' "$TMP_DIR/eula.json"; then
        log "EULA already accepted"
        return
    fi
    sed -E 's/"accepted"[[:space:]]*:[[:space:]]*false/"accepted":true/' \
        "$TMP_DIR/eula.json" > "$TMP_DIR/eula-accepted.json"
    # EULA 原文含 Unicode 弯引号（‘ ’）。不能把 JSON 当作命令行参数传给 curl：
    # Windows 上 curl.exe 是原生程序，参数会被转成系统 ANSI 代码页（GBK 等）导致
    # "Invalid UTF-8 start byte"，必须从文件经 stdin 以原始字节传入。
    HTTP_STATUS="$(curl -sS -o "$RESP_FILE" -w '%{http_code}' \
        -u "${NEXUS_ADMIN_USER}:${NEXUS_ADMIN_PASSWORD}" -X POST \
        -H 'Content-Type: application/json' --data-binary @- \
        "${NEXUS_URL}/service/rest/v1/system/eula" \
        < "$TMP_DIR/eula-accepted.json" 2>/dev/null)" || HTTP_STATUS="000"
    case "$HTTP_STATUS" in
        200|204)
            log "EULA accepted"
            ;;
        *)
            die "failed to accept EULA (HTTP ${HTTP_STATUS}): $(cat "$RESP_FILE" 2>/dev/null || true)"
            ;;
    esac
}

ensure_eula_accepted

ensure_repo() {
    local name="$1" type="$2" payload="$3"
    http GET "/service/rest/v1/repositories/${name}"
    if [ "$HTTP_STATUS" = "200" ]; then
        log "repository ${name} already exists"
        return
    fi
    http POST "/service/rest/v1/repositories/npm/${type}" "$payload"
    case "$HTTP_STATUS" in
        201|204)
            log "created repository ${name} (${type})"
            ;;
        *)
            die "failed to create repository ${name} (HTTP ${HTTP_STATUS}): $(cat "$RESP_FILE" 2>/dev/null || true)"
            ;;
    esac
}

ensure_repo "$HOSTED_REPO" "hosted" "$(cat <<EOF
{
  "name": "${HOSTED_REPO}",
  "online": true,
  "storage": {
    "blobStoreName": "default",
    "strictContentTypeValidation": true,
    "writePolicy": "ALLOW_ONCE"
  }
}
EOF
)"

ensure_repo "$PROXY_REPO" "proxy" "$(cat <<EOF
{
  "name": "${PROXY_REPO}",
  "online": true,
  "storage": {
    "blobStoreName": "default",
    "strictContentTypeValidation": true
  },
  "proxy": {
    "remoteUrl": "${NEXUS_NPM_PROXY_URL}",
    "contentMaxAge": 1440,
    "metadataMaxAge": 1440
  },
  "negativeCache": {
    "enabled": true,
    "timeToLive": 1440
  },
  "httpClient": {
    "blocked": false,
    "autoBlock": true
  }
}
EOF
)"

ensure_repo "$GROUP_REPO" "group" "$(cat <<EOF
{
  "name": "${GROUP_REPO}",
  "online": true,
  "storage": {
    "blobStoreName": "default",
    "strictContentTypeValidation": true
  },
  "group": {
    "memberNames": ["${HOSTED_REPO}", "${PROXY_REPO}"]
  }
}
EOF
)"

# 匿名只读：Nexus 默认的 nx-anonymous 角色已含
# nx-repository-view-*-*-read / browse，开启匿名访问即可读取 group。
http PUT "/service/rest/v1/security/anonymous" \
    '{"enabled":true,"userId":"anonymous","realmName":"NexusAuthorizingRealm"}'
case "$HTTP_STATUS" in
    200|204)
        log "anonymous read access enabled"
        ;;
    *)
        die "failed to enable anonymous access (HTTP ${HTTP_STATUS}): $(cat "$RESP_FILE" 2>/dev/null || true)"
        ;;
esac

# 发布角色：只给 hosted 的 add/edit + 仓库 read/browse，以及 group 的 read/browse；
# 不给 delete，不给 admin。
ROLE_PAYLOAD="$(cat <<EOF
{
  "id": "${PUBLISHER_ROLE}",
  "name": "${PUBLISHER_ROLE}",
  "description": "DSHHub plugin publisher: publish to ${HOSTED_REPO}, read ${GROUP_REPO}",
  "privileges": [
    "nx-repository-view-npm-${HOSTED_REPO}-browse",
    "nx-repository-view-npm-${HOSTED_REPO}-read",
    "nx-repository-view-npm-${HOSTED_REPO}-add",
    "nx-repository-view-npm-${HOSTED_REPO}-edit",
    "nx-repository-view-npm-${GROUP_REPO}-browse",
    "nx-repository-view-npm-${GROUP_REPO}-read"
  ],
  "roles": []
}
EOF
)"

http GET "/service/rest/v1/security/roles/${PUBLISHER_ROLE}"
if [ "$HTTP_STATUS" = "200" ]; then
    http PUT "/service/rest/v1/security/roles/${PUBLISHER_ROLE}" "$ROLE_PAYLOAD"
else
    http POST "/service/rest/v1/security/roles" "$ROLE_PAYLOAD"
fi
case "$HTTP_STATUS" in
    200|201|204)
        log "role ${PUBLISHER_ROLE} ensured"
        ;;
    *)
        die "failed to create/update role ${PUBLISHER_ROLE} (HTTP ${HTTP_STATUS}): $(cat "$RESP_FILE" 2>/dev/null || true)"
        ;;
esac

USER_PAYLOAD="$(cat <<EOF
{
  "userId": "${NPM_USERNAME}",
  "firstName": "DSHHub",
  "lastName": "Publisher",
  "emailAddress": "dshhub@example.org",
  "password": "${NPM_PASSWORD}",
  "status": "active",
  "source": "default",
  "roles": ["${PUBLISHER_ROLE}"]
}
EOF
)"

http POST "/service/rest/v1/security/users" "$USER_PAYLOAD"
if [ "$HTTP_STATUS" = "400" ]; then
    # 已存在：更新密码与角色，保证与后端配置一致。
    http PUT "/service/rest/v1/security/users/${NPM_USERNAME}" "$USER_PAYLOAD"
fi
case "$HTTP_STATUS" in
    200|201|204)
        log "user ${NPM_USERNAME} ensured"
        ;;
    *)
        die "failed to create/update user ${NPM_USERNAME} (HTTP ${HTTP_STATUS}): $(cat "$RESP_FILE" 2>/dev/null || true)"
        ;;
esac

log "ready:"
log "  read  (group):  ${NEXUS_URL}/repository/${GROUP_REPO}/"
log "  write (hosted): ${NEXUS_URL}/repository/${HOSTED_REPO}/"
log "  proxy:          ${NEXUS_URL}/repository/${PROXY_REPO}/ -> ${NEXUS_NPM_PROXY_URL}"
log "  publisher:      ${NPM_USERNAME}"
