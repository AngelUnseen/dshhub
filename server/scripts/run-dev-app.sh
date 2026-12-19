#!/usr/bin/env bash

set -euo pipefail

SERVER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PROFILE="${SPRING_PROFILES_ACTIVE:-local}"
BUILD_LOG="$(cd "$SERVER_DIR/.." && pwd)/.dev/server-build.log"

cd "$SERVER_DIR"

# The build output is kept out of the application log, but a failure must not
# exit silently: without this, a locked jar or a broken compile looked like a
# successful restart that never came up.
mkdir -p "$(dirname "$BUILD_LOG")"
if ! ./mvnw -pl dshhub-app -am clean package -DskipTests >"$BUILD_LOG" 2>&1; then
  echo "Backend build failed. Last lines of $BUILD_LOG:" >&2
  tail -n 40 "$BUILD_LOG" >&2
  exit 1
fi

APP_JAR="$(find dshhub-app/target -maxdepth 1 -type f -name 'dshhub-app-*.jar' ! -name '*.original' | head -n 1)"
if [[ -z "$APP_JAR" ]]; then
  echo "Could not locate packaged dshhub-app jar under dshhub-app/target" >&2
  exit 1
fi

exec "${JAVA_BIN:-java}" -jar "$APP_JAR" --spring.profiles.active="$PROFILE" "$@"
