#!/usr/bin/env bash
# Starts the app on a NEW, EMPTY data folder filled with the fictional set only (AGENTS.md hard rule 1), so a page can be looked at and
# photographed (ui-checker, the owner) without anyone's real data. Stops with Ctrl-C and deletes the folder.
#
#   bash scripts/dev/demo.sh          # http://127.0.0.1:8090
#   bash scripts/dev/demo.sh 8091     # another port
#
# The data folder is never an argument and never taken from the environment: it is made here with mktemp, and everything that could
# point the app elsewhere is unset first. Needs a JDK 25 (JAVA_HOME or on PATH). The code is in src/test/java/finances/dev (test scope,
# so it is not in the released jar).
set -euo pipefail
cd "$(dirname "$0")/../.."

port="${1:-8090}"
case "$port" in
  '' | *[!0-9]*) echo "Usage: bash scripts/dev/demo.sh [port]" >&2; exit 2 ;;
esac
if [ "$port" -lt 1 ] || [ "$port" -gt 65535 ]; then
  echo "Usage: bash scripts/dev/demo.sh [port]  (1 to 65535)" >&2
  exit 2
fi
if [ "$#" -gt 1 ]; then
  echo "Usage: bash scripts/dev/demo.sh [port]" >&2
  exit 2
fi

# Nothing from the caller's environment may reach the demo (the real installation's folder, any Spring or logging setting).
for name in $(compgen -e | grep -E '^(FINANCES_|SPRING_|LOGGING_)' || true); do
  unset "$name"
done

folder="$(mktemp -d "${TMPDIR:-/tmp}/finances-demo.XXXXXX")"
child=""
cleanup() {
  if [ -n "$child" ] && kill -0 "$child" 2>/dev/null; then
    kill "$child" 2>/dev/null || true
    wait "$child" 2>/dev/null || true
  fi
  rm -rf "$folder"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

echo "Demo data folder (temporary, deleted on exit): $folder"
echo "Starting on http://127.0.0.1:$port ; Ctrl-C stops it."
# In the background and waited for, so that a plain kill of this script (not only Ctrl-C) stops the app and removes the folder.
./mvnw -B -ntp -q -DskipTests test-compile spring-boot:test-run \
  -Dspring-boot.run.main-class=finances.dev.DemoApplication \
  -Dspring-boot.run.arguments="$folder $port" &
child=$!
wait "$child"
