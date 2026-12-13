#!/usr/bin/env bash

# Start/stop/status helper for long-running dev processes.
#
# On Git Bash (Windows) `exec` cannot replace a running bash with a native
# program: the wrapper bash stays alive and spawns java.exe as its child. Killing
# the recorded wrapper PID therefore leaves the JVM (and the port it serves)
# running, which made `make dev-server-restart` silently keep the old backend.
# The pid file now records the wrapper pid, its Windows pid and its process
# group so `stop` can terminate the whole process tree instead of one wrapper.

set -euo pipefail

usage() {
  echo "Usage:" >&2
  echo "  $0 status --pid-file <file>" >&2
  echo "  $0 stop --pid-file <file>" >&2
  echo "  $0 start --pid-file <file> --log-file <file> --cwd <dir> -- <command...>" >&2
  echo "" >&2
  echo "The pid file records: line 1 = wrapper pid, line 2 = Windows pid (Git Bash)," >&2
  echo "line 3 = process group id. Line 1 is the only required value." >&2
  exit 2
}

require_value() {
  local flag="$1"
  local value="${2:-}"
  if [[ -z "$value" ]]; then
    echo "Missing value for $flag" >&2
    usage
  fi
}

resolve_path() {
  local path="$1"
  if [[ "$path" = /* ]]; then
    printf '%s\n' "$path"
  else
    printf '%s/%s\n' "$(pwd)" "$path"
  fi
}

is_windows() {
  case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW* | MSYS* | CYGWIN*) return 0 ;;
    *) return 1 ;;
  esac
}

winpid_of() {
  local pid="$1"
  [[ -n "$pid" ]] || return 0
  if [[ -r "/proc/$pid/winpid" ]]; then
    tr -d '[:space:]' <"/proc/$pid/winpid" 2>/dev/null || true
  fi
}

pgid_of() {
  local pid="$1"
  [[ -n "$pid" ]] || return 0
  ps -p "$pid" 2>/dev/null | awk 'NR==2 {print $3}' | tr -d '[:space:]' || true
}

winpid_alive() {
  local winpid="$1"
  [[ -n "$winpid" ]] || return 1
  command -v tasklist >/dev/null 2>&1 || return 1
  tasklist //FI "PID eq $winpid" //NH 2>/dev/null | grep -qw "$winpid"
}

wait_for_exit() {
  local pid="$1"
  for _ in $(seq 1 50); do
    if ! kill -0 "$pid" 2>/dev/null; then
      return 0
    fi
    sleep 0.1
  done
  return 1
}

# Prints every MSYS descendant of the given MSYS pid, breadth first.
# Needed on Git Bash: MSYS fork children do not keep the Windows parent link
# (sleep.exe's Windows parent is not the shell that forked it), so a Windows
# tree kill cannot reach them.
msys_descendants() {
  local root="$1"
  local ps_out frontier level_pid child next out=""
  ps_out="$(ps 2>/dev/null || true)"
  frontier="$root"
  while [[ -n "$frontier" ]]; do
    next=""
    for level_pid in $frontier; do
      for child in $(printf '%s\n' "$ps_out" | awk -v parent="$level_pid" '$2 == parent {print $1}'); do
        out="$out $child"
        next="$next $child"
      done
    done
    frontier="$next"
  done
  printf '%s' "$out"
}

# Records from the pid file (empty when a value is absent).
PID=""
WINPID=""
PGID=""

read_pid_file() {
  PID=""
  WINPID=""
  PGID=""
  [[ -f "$pid_file" ]] || return 0
  PID="$(sed -n '1p' "$pid_file" 2>/dev/null | tr -d '[:space:]' || true)"
  WINPID="$(sed -n '2p' "$pid_file" 2>/dev/null | tr -d '[:space:]' || true)"
  PGID="$(sed -n '3p' "$pid_file" 2>/dev/null | tr -d '[:space:]' || true)"
  [[ "$PID" =~ ^[0-9]+$ ]] || PID=""
  [[ "$WINPID" =~ ^[0-9]+$ ]] || WINPID=""
  [[ "$PGID" =~ ^[0-9]+$ ]] || PGID=""
}

is_running() {
  read_pid_file
  if [[ -z "$PID" ]] || ((PID <= 1)) || ! kill -0 "$PID" 2>/dev/null; then
    rm -f "$pid_file" 2>/dev/null || true
    return 1
  fi
  return 0
}

cmd="${1:-}"
[[ -n "$cmd" ]] || usage
shift || true

pid_file=""
log_file=""
cwd=""

case "$cmd" in
  status | stop)
    while [[ $# -gt 0 ]]; do
      case "$1" in
        --pid-file)
          require_value "$1" "${2:-}"
          pid_file="$2"
          shift 2
          ;;
        *)
          usage
          ;;
      esac
    done
    [[ -n "$pid_file" ]] || usage
    ;;
  start)
    while [[ $# -gt 0 ]]; do
      case "$1" in
        --pid-file)
          require_value "$1" "${2:-}"
          pid_file="$2"
          shift 2
          ;;
        --log-file)
          require_value "$1" "${2:-}"
          log_file="$2"
          shift 2
          ;;
        --cwd)
          require_value "$1" "${2:-}"
          cwd="$2"
          shift 2
          ;;
        --)
          shift
          break
          ;;
        *)
          usage
          ;;
      esac
    done
    [[ -n "$pid_file" && -n "$log_file" && -n "$cwd" && $# -gt 0 ]] || usage
    ;;
  *)
    usage
    ;;
esac

case "$cmd" in
  status)
    is_running "$pid_file"
    ;;
  stop)
    if ! is_running "$pid_file"; then
      if is_windows && winpid_alive "${WINPID:-}"; then
        echo "warning: wrapper pid is gone but Windows pid $WINPID is still alive." >&2
        echo "warning: a leftover child process may still hold the port; inspect it with" >&2
        echo "warning:   tasklist //FI \"PID eq $WINPID\"" >&2
        echo "warning: and clean it up with: taskkill //T //F //PID $WINPID" >&2
      fi
      rm -f "$pid_file"
      exit 0
    fi

    pid="$PID"
    if is_windows; then
      # Kill the whole tree: a native child (java.exe, node.exe) outlives its
      # wrapper bash and would keep the port bound. Resolve the live Windows pid
      # first: `exec` re-spawns the wrapper, so the recorded one can be stale
      # while the MSYS pid stays the same.
      winpid="$(winpid_of "$pid")"
      [[ -n "$winpid" ]] || winpid="$WINPID"
      descendants="$(msys_descendants "$pid")"
      if winpid_alive "$winpid"; then
        taskkill //T //F //PID "$winpid" >/dev/null 2>&1 || true
      fi
      for child in $descendants; do
        ((child > 1)) || continue
        kill -9 "$child" 2>/dev/null || true
      done
    else
      if [[ -n "$PGID" ]] && ((PGID > 1)) && [[ "$PGID" != "$(pgid_of $$)" ]]; then
        kill -TERM "-$PGID" 2>/dev/null || true
      fi
    fi

    kill "$pid" 2>/dev/null || true
    if ! wait_for_exit "$pid"; then
      kill -9 "$pid" 2>/dev/null || true
      wait_for_exit "$pid" || true
    fi
    rm -f "$pid_file"
    ;;
  start)
    pid_file="$(resolve_path "$pid_file")"
    log_file="$(resolve_path "$log_file")"
    cwd="$(resolve_path "$cwd")"
    mkdir -p "$(dirname "$pid_file")" "$(dirname "$log_file")"
    if is_running "$pid_file"; then
      echo "Process already running with PID $PID" >&2
      exit 1
    fi
    rm -f "$pid_file"

    (
      cd "$cwd"
      if command -v setsid >/dev/null 2>&1; then
        setsid "$@" >>"$log_file" 2>&1 </dev/null &
      else
        nohup "$@" >>"$log_file" 2>&1 </dev/null &
      fi
      child_pid=$!
      disown "$child_pid" 2>/dev/null || true

      child_winpid=""
      for _ in $(seq 1 50); do
        child_winpid="$(winpid_of "$child_pid")"
        if [[ -n "$child_winpid" ]]; then
          break
        fi
        sleep 0.1
      done
      child_pgid="$(pgid_of "$child_pid")"

      {
        echo "$child_pid"
        echo "$child_winpid"
        echo "$child_pgid"
      } >"$pid_file"
    )
    ;;
esac
