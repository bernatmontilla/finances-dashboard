#!/usr/bin/env bash
# Exercises .github/scripts/risky-files.sh against a fixture labeler.yml in a temporary folder.
# Run by scripts/dev/build.sh, so CI runs it. Fictional paths only.
set -euo pipefail
cd "$(dirname "$0")/../.."
RISKY="$PWD/.github/scripts/risky-files.sh"

root=$(mktemp -d)
trap 'rm -rf -- "$root"' EXIT
failures=0
fail() { printf 'FAIL: %s\n' "$*"; failures=$((failures + 1)); }

# Copies the shape and the kinds of globs of the real labeler.yml, with a comment between keys.
cat > "$root/labeler.yml" <<'YML'
# Comment at the top.
risk:high:
  - changed-files:
      - any-glob-to-any-file:
          # A comment inside the list.
          - src/*/java/finances/money/**
          - src/*/java/finances/web/**
          - src/main/resources/db/migration/**
          - src/main/resources/application*
          - pom.xml
          - mvnw
          - .mvn/**
          - .github/**
          - .claude/**
          - AGENTS.md
          - scripts/dev/**   # trailing comment
other:
  - changed-files:
      - any-glob-to-any-file:
          - docs/**
YML
printf 'risk:high:\n  - changed-files:\n      - any-glob-to-any-file:\n          - pom.xml\n' > "$root/crlf.yml"
sed -i 's/$/\r/' "$root/crlf.yml"
printf 'other:\n  - changed-files:\n      - any-glob-to-any-file:\n          - pom.xml\n' > "$root/norisk.yml"

risky() { bash "$RISKY" "$1"; }

printed=(
  src/main/java/finances/money/Cents.java
  src/test/java/finances/web/ExampleTest.java
  pom.xml
  .mvn/wrapper/maven-wrapper.properties
  .github/workflows/ci.yml
  .github/scripts/risky-files.sh
  AGENTS.md
  src/main/resources/application.properties
  src/main/resources/db/migration/V99__example.sql
  scripts/dev/build.sh
  .claude/agents/reviewer.md
)
not_printed=(
  docs/NEXT.md
  docs/AGENTS.md
  README.md
  mvnw-notes.md
  src/main/java/finances/insights/Example.java
  docs/product/PRODUCT.md
)

out=$(printf '%s\n' "${printed[@]}" "${not_printed[@]}" | risky "$root/labeler.yml")
for p in "${printed[@]}"; do
  grep -qxF -- "$p" <<<"$out" || fail "$p must be risky"
done
for p in "${not_printed[@]}"; do
  grep -qxF -- "$p" <<<"$out" && fail "$p must not be risky"
done
[ "$(wc -l <<<"$out")" -eq "${#printed[@]}" ] || fail "only the risky paths are printed, in the order given"

# Globs under another label do not count.
[ -z "$(printf 'docs/NEXT.md\n' | risky "$root/labeler.yml")" ] || fail "a glob of another label must not count"

# Empty input prints nothing and exits 0.
: > "$root/empty"
out=$(risky "$root/labeler.yml" < "$root/empty") || fail "empty input must exit 0"
[ -z "$out" ] || fail "empty input must print nothing"

# A labeler without a risk: key prints nothing; a missing file fails.
[ -z "$(printf 'pom.xml\n' | risky "$root/norisk.yml")" ] || fail "no risk: key must print nothing"
if printf 'pom.xml\n' | risky "$root/missing.yml" 2>/dev/null; then fail "a missing labeler.yml must fail"; fi

# YAML quotes around a glob are not part of it; a key with a trailing comment still ends the section.
printf 'risk:high: # note\n  - changed-files:\n      - any-glob-to-any-file:\n          - "**/*.sql"\n          - '"'"'pom.xml'"'"'\nother: # note\n  - changed-files:\n      - any-glob-to-any-file:\n          - docs/**\n' > "$root/quoted.yml"
[ "$(printf 'x/y.sql\npom.xml\ndocs/a.md\n' | risky "$root/quoted.yml")" = $'x/y.sql\npom.xml' ] || fail "quoted globs and keys with comments"

# A glob bash cannot match, or a risk: key without globs, fails instead of matching less.
printf 'risk:high:\n  - changed-files:\n      - any-glob-to-any-file:\n          - "{a,b}/**"\n' > "$root/brace.yml"
if printf 'a/x\n' | risky "$root/brace.yml" 2>/dev/null; then fail "a brace glob must fail"; fi
printf 'risk:high:\n  - changed-files:\n' > "$root/noglobs.yml"
if printf 'pom.xml\n' | risky "$root/noglobs.yml" 2>/dev/null; then fail "a risk: key without globs must fail"; fi

# Windows line endings and a last line without a newline.
[ "$(printf 'pom.xml\nREADME.md' | risky "$root/crlf.yml")" = pom.xml ] || fail "CRLF labeler.yml"
[ "$(printf 'README.md\npom.xml' | risky "$root/labeler.yml")" = pom.xml ] || fail "last path without a newline"

# The real labeler.yml still has globs (the test above would pass vacuously on a broken parser).
[ -n "$(printf 'pom.xml\n' | risky .github/labeler.yml)" ] || fail "the real labeler.yml marks pom.xml risky"

if [ "$failures" -ne 0 ]; then
  printf '%s check(s) of risky-files.sh failed\n' "$failures"
  exit 1
fi
echo "risky-files.sh: all checks passed"
