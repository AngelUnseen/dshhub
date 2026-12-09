#!/usr/bin/env bash
#
# 校正本地/自托管数据库的角色、密码与库，使其与 compose 环境变量一致（幂等，不删数据）。
#
# 为什么需要这一步：PostgreSQL 的 POSTGRES_USER / POSTGRES_DB / POSTGRES_PASSWORD 只在数据目录
# **为空时**由 initdb 生效。卷一旦存在，改 compose、改项目名、改 .env.release 都不会重建角色，
# 后端拿到的就是 "password authentication failed for user ..."（角色不存在时 PostgreSQL 也回
# 28P01，看起来像密码错）。`make dev` / `make dev-all` 之前不会发现这种漂移，只在后端启动时才炸。
#
# 用法：
#   bash scripts/db-bootstrap.sh                     # 补建/对齐（默认 compose 项目 dshhub）
#   bash scripts/db-bootstrap.sh --check             # 只校验，不写
#   bash scripts/db-bootstrap.sh --project dshhub-prod --env-file .env.release
#   POSTGRES_BOOTSTRAP_USER=skillhub bash scripts/db-bootstrap.sh
#     ↑ 当卷由**更早的项目身份**初始化（现有超级用户不是当前 POSTGRES_USER）时，用它指定一个
#       能登录的超级用户；脚本自己找得到时无需传。
#
# 需要清空重建（会丢数据）时用 `make db-reset`，不要在这里做破坏性操作。
set -euo pipefail

PROJECT="${COMPOSE_PROJECT_NAME:-${DEV_COMPOSE_PROJECT_NAME:-dshhub}}"
SERVICE="${POSTGRES_SERVICE:-postgres}"
DB_USER="${POSTGRES_USER:-dshhub}"
DB_NAME="${POSTGRES_DB:-dshhub}"
DB_PASS="${POSTGRES_PASSWORD:-dshhub_dev}"
COMPOSE_FILE_ARGS=()
CHECK_ONLY=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --check) CHECK_ONLY=1; shift ;;
    --project) PROJECT="${2:?--project 需要值}"; shift 2 ;;
    --service) SERVICE="${2:?--service 需要值}"; shift 2 ;;
    --env-file) COMPOSE_FILE_ARGS+=(--env-file "${2:?--env-file 需要值}"); shift 2 ;;
    -f|--file) COMPOSE_FILE_ARGS+=(-f "${2:?--file 需要值}"); shift 2 ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done

compose() { docker compose -p "$PROJECT" "${COMPOSE_FILE_ARGS[@]+"${COMPOSE_FILE_ARGS[@]}"}" "$@"; }

psql_as() {
  local role="$1"; shift
  compose exec -T "$SERVICE" psql -X -q -t -A -U "$role" -d postgres "$@"
}

ensure_service() {
  if [[ -z "$(compose ps -q "$SERVICE" 2>/dev/null)" ]]; then
    echo "==> $SERVICE 未运行，启动中…"
    compose up -d --wait "$SERVICE" >/dev/null
  fi
  for _ in $(seq 1 30); do
    if compose exec -T "$SERVICE" pg_isready -q -d postgres >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "错误：$SERVICE 在 30 秒内没有就绪，先看 docker compose logs $SERVICE" >&2
  return 1
}

find_superuser() {
  local candidate
  for candidate in ${POSTGRES_BOOTSTRAP_USER:-} "$DB_USER" postgres; do
    [[ -n "$candidate" ]] || continue
    if [[ "$(psql_as "$candidate" -c "select rolsuper from pg_roles where rolname = current_user" 2>/dev/null)" == "t" ]]; then
      echo "$candidate"
      return 0
    fi
  done
  return 1
}

verify_login() {
  # 走 TCP 而不是本地 socket：后端就是这条路径，socket 的 trust 认证会掩盖密码问题。
  compose exec -T -e PGPASSWORD="$DB_PASS" "$SERVICE" \
    psql -X -q -t -A -h 127.0.0.1 -U "$DB_USER" -d "$DB_NAME" -c 'select 1' 2>/dev/null | grep -qx 1
}

report_drift() {
  # 只读诊断：把「看起来像密码错」翻译成「到底缺什么」。
  # 角色名无法凭空枚举（pg_authid 只能通过连接读取），因此这里只在能连上超级用户时才能确诊。
  local super
  if ! super="$(find_superuser)"; then
    echo "  无法以候选超级用户连接（已尝试：${POSTGRES_BOOTSTRAP_USER:-} $DB_USER postgres）。" >&2
    echo "  数据目录是首次 initdb 时创建的，POSTGRES_USER 之后不会重建角色。" >&2
    echo "  本卷的初始超级用户不是上面这些，请指定后重跑：" >&2
    echo "    POSTGRES_BOOTSTRAP_USER=<本集群超级用户> make db-bootstrap" >&2
    echo "  不确定是哪个、且可丢弃数据时：make db-reset" >&2
    return
  fi
  local has_role has_db
  has_role="$(psql_as "$super" -c "select 1 from pg_roles where rolname = '$DB_USER'" || true)"
  has_db="$(psql_as "$super" -c "select 1 from pg_database where datname = '$DB_NAME'" || true)"
  [[ "$has_role" == "1" ]] || echo "  缺少角色：$DB_USER" >&2
  [[ "$has_db" == "1" ]] || echo "  缺少数据库：$DB_NAME" >&2
}

main() {
  ensure_service

  if [[ "$CHECK_ONLY" == "1" ]]; then
    if verify_login; then
      echo "数据库可登录：$DB_USER@$DB_NAME（项目 $PROJECT）"
      return 0
    fi
    echo "数据库不可登录：$DB_USER@$DB_NAME（项目 $PROJECT）" >&2
    report_drift
    echo "  修复：make db-bootstrap（只补建，不删数据）；确认可清空时用 make db-reset" >&2
    return 1
  fi

  local super
  if ! super="$(find_superuser)"; then
    echo "错误：找不到可登录的超级用户，无法补建角色。" >&2
    report_drift
    exit 1
  fi

  # psql 变量 + format(%I/%L) 做标识符/字面量转义，避免密码里的引号破坏语句。
  psql_as "$super" -v ON_ERROR_STOP=1 \
    -v role="$DB_USER" -v pwd="$DB_PASS" -v db="$DB_NAME" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'role', :'pwd')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role') \gexec
SELECT format('ALTER ROLE %I LOGIN PASSWORD %L', :'role', :'pwd')
WHERE EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role') \gexec
SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'role')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') \gexec
SELECT format('ALTER DATABASE %I OWNER TO %I', :'db', :'role')
WHERE EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db'
              AND pg_get_userbyid(datdba) <> :'role') \gexec
SQL

  if verify_login; then
    echo "数据库已对齐：$DB_USER@$DB_NAME（项目 $PROJECT，以 $super 身份校正）"
    return 0
  fi
  echo "错误：补建后仍无法用 $DB_USER@$DB_NAME 登录。" >&2
  report_drift
  exit 1
}

main
