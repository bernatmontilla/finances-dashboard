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
if [ "$#" -gt 1 ]; then
  echo "Usage: bash scripts/dev/demo.sh [port]" >&2
  exit 2
fi

# Nothing from the caller's environment may reach the demo (the real installation's folder, a config location, a JSON of properties).
for name in $(compgen -e | grep -E '^(FINANCES_|SPRING_APPLICATION_JSON$|SPRING_CONFIG_)' || true); do
  unset "$name"
done

folder="$(mktemp -d "${TMPDIR:-/tmp}/finances-demo.XXXXXX")"
trap 'rm -rf "$folder"' EXIT
trap 'exit 130' INT TERM

echo "Demo data folder (temporary, deleted on exit): $folder"
echo "Starting on http://127.0.0.1:$port ; Ctrl-C stops it."
./mvnw -B -ntp -q -DskipTests test-compile spring-boot:test-run \
  -Dspring-boot.run.main-class=finances.dev.DemoApplication \
  -Dspring-boot.run.arguments="$folder $port"
