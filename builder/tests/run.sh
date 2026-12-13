#!/usr/bin/env sh
# Run the builder acceptance harness against the real image.
#
# The harness needs bun/npm/tar and the same Node major as production, so it runs
# inside the image instead of on the host. `read_only` and the tmpfs are compose
# settings; a test container gets a writable /work so several servers can share it.
set -eu

root="$(cd "$(dirname "$0")/.." && pwd)"
image="dshhub-builder:test"

# Docker Desktop on Windows needs a drive path (D:/x), not the MSYS path
# (/d/x) that Git Bash hands us. Everywhere else the resolved path is correct.
case "$root" in
  /[a-zA-Z]/*) root="$(echo "$root" | sed -e 's#^/\([a-zA-Z]\)/#\1:/#')" ;;
esac

docker build -t "$image" "$root"
# MSYS rewrites the container path in -v into a host path unless conversion is off.
MSYS_NO_PATHCONV=1 docker run --rm \
  -v "$root/tests:/tests:ro" \
  --workdir /app \
  "$image" node /tests/harness.mjs
