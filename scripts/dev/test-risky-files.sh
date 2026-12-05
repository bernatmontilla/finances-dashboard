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
printf 'risk:high: # note\n  - changed-files:\n      - any-glob-to-any-file:\n          - "x/*.sql"\n          - '"'"'pom.xml'"'"'\nother: # note\n  - changed-files:\n      - any-glob-to-any-file:\n          - docs/**\n' > "$root/quoted.yml"
[ "$(printf 'x/y.sql\npom.xml\ndocs/a.md\n' | risky "$root/quoted.yml")" = $'x/y.sql\npom.xml' ] || fail "quoted globs and keys with comments"

# A glob bash cannot match, or a risk: key without globs, fails instead of matching less.
printf 'risk:high:\n  - changed-files:\n      - any-glob-to-any-file:\n          - "{a,b}/**"\n' > "$root/brace.yml"
if printf 'a/x\n' | risky "$root/brace.yml" 2>/dev/null; then fail "a brace glob must fail"; fi
printf 'risk:high:\n  - changed-files:\n' > "$root/noglobs.yml"
if printf 'pom.xml\n' | risky "$root/noglobs.yml" 2>/dev/null; then fail "a risk: key without globs must fail"; fi

# Windows line endings and a last line without a newline.
[ "$(printf 'pom.xml\nREADME.md' | risky "$root/crlf.yml")" = pom.xml ] || fail "CRLF labeler.yml"
[ "$(printf 'README.md\npom.xml' | risky "$root/labeler.yml")" = pom.xml ] || fail "last path without a newline"

# --- Fail closed on anything outside the grammar (#401). Every fixture below must exit non-zero with
# empty stdout and a line number on stderr; only risk sections and `risk:` lines are strict.
risk_head='risk:high:\n  - changed-files:\n      - any-glob-to-any-file:\n'
refuses() {   # refuses <name> <labeler content, printf format>
  local name=$1 out err
  printf -- "$2" > "$root/refuse.yml"
  if out=$(printf 'pom.xml\nx.sql\na/b\n' | bash "$RISKY" "$root/refuse.yml" 2>"$root/err"); then
    fail "$name must exit non-zero"
  fi
  [ -z "$out" ] || fail "$name must print nothing on stdout"
  grep -qE ':[0-9]+:' "$root/err" || fail "$name must name the line on stderr"
}
refuses "inline glob"         'risk:high:\n  - changed-files:\n      - any-glob-to-any-file: pom.xml\n'
refuses "flow list"           'risk:high:\n  - changed-files:\n      - any-glob-to-any-file: ['"'"'pom.xml'"'"']\n'
refuses "bare flow list"      "${risk_head}          - ['pom.xml']\n"
refuses "head-branch"         'risk:high:\n  - head-branch:\n      - ^feature/\n'
refuses "any wrapper"         'risk:high:\n  - any:\n      - changed-files:\n          - any-glob-to-any-file:\n              - pom.xml\n'
refuses "all-globs-to-any-file" 'risk:high:\n  - changed-files:\n      - all-globs-to-any-file:\n          - pom.xml\n'
refuses "any-glob-to-all-files" 'risk:high:\n  - changed-files:\n      - any-glob-to-all-files:\n          - pom.xml\n'
refuses "all-globs-to-all-files" 'risk:high:\n  - changed-files:\n      - all-globs-to-all-files:\n          - pom.xml\n'
refuses "base-branch"         'risk:high:\n  - base-branch:\n      - ^main$\n'
refuses "double-quoted key"   '"risk:high":\n  - changed-files:\n      - any-glob-to-any-file:\n          - pom.xml\n'
refuses "single-quoted key"   "'risk:high':\n  - changed-files:\n      - any-glob-to-any-file:\n          - pom.xml\n"
refuses "indented quoted key" "${risk_head}          - pom.xml\n  'risk:low':\n      - x\n"
refuses "document marker"     "---\n${risk_head}          - pom.xml\n"
refuses "alias"               "${risk_head}          - *globs\n"
refuses "anchor"              "${risk_head}          - &globs pom.xml\n"
refuses "tab-indented glob"   "${risk_head}\t\t\t- pom.xml\n"
refuses "double-star slash"   "${risk_head}          - '**/x.sql'\n"
refuses "leading double-star slash" "${risk_head}          - **/x.sql\n"
refuses "block scalar"        "${risk_head}          - |\n"
refuses "bracket glob"        "${risk_head}          - 'src/[ab].java'\n"
refuses "paren glob"          "${risk_head}          - 'src/(a).java'\n"
refuses "backslash glob"      "${risk_head}          - 'src/a\\\\b'\n"
refuses "hash glob"           "${risk_head}          - 'src/a#b'\n"
refuses "space glob"          "${risk_head}          - 'src/a b'\n"
refuses "negated glob"        "${risk_head}          - '!src/a'\n"
refuses "brace glob"          "${risk_head}          - '{a,b}/x'\n"
refuses "item at column 0"    "risk:high:\n- pom.xml\n"
refuses "key with inline value" 'risk:high: [x]\n  - changed-files:\n      - any-glob-to-any-file:\n          - pom.xml\n'
refuses "unquoted glob with spaces" "${risk_head}          - src/a b\n"
refuses "a line that is not a list item" "${risk_head}          pom.xml\n"

# A lone carriage return inside a line is a YAML line break that `read` does not see (#477): it
# would hide a risk: key, or turn the rest of a risk item into a comment. Both forms must fail.
refuses "lone CR hides a risk key"  'docs:\n  - x\rrisk:high:\r  - pom.xml\n'
refuses "lone CR after a comment key" 'docs: #\rrisk:high:\r  - changed-files:\r  - pom.xml\n'
refuses "lone CR inside a comment"  '# c\rrisk:high:\r  - pom.xml\n'
refuses "lone CR cuts a risk item"  "${risk_head}          - pom.xml #\r          - deploy/**\n"
printf -- "${risk_head}          - pom.xml\n" | sed 's/$/\r/' > "$root/crlf2.yml"
[ "$(printf 'pom.xml\n' | risky "$root/crlf2.yml")" = pom.xml ] || fail "CRLF line endings still parse"

# A single-string glob under the key is the one inline form we refuse and the fix is a list item.
# A glob with `#` not after a space is a glob, not a comment: it fails, a comment after a space is fine.
printf -- "${risk_head}          - pom.xml #note\n" > "$root/c.yml"
[ "$(printf 'pom.xml\n' | risky "$root/c.yml")" = pom.xml ] || fail "a trailing comment after a space"

# A top-level x.sql: the refused **/ would have matched it in minimatch but not in bash.
printf -- "${risk_head}          - \"*.sql\"\n" > "$root/sql.yml"
[ "$(printf 'x.sql\na/x.sql\n' | risky "$root/sql.yml")" = $'x.sql\na/x.sql' ] || fail "top-level and nested .sql with *.sql"

# Only risk sections and risk: lines are strict: a non-risk label may use any other form.
cat > "$root/lenient.yml" <<'YML'
risk:high:
  - changed-files:
      - any-glob-to-any-file:
          - pom.xml
docs:
  - changed-files:
      - any-glob-to-any-file: docs/README.md
      - any-glob-to-any-file: ['a b', "c#d"]
  - head-branch: ['^docs/']
  - any:
      - all:
          - '**/*.md'
          - '!{a,b}/x'
    base-branch: &main main
  - *main
	- tab-indented
YML
[ "$(printf 'pom.xml\ndocs/a.md\n' | risky "$root/lenient.yml")" = pom.xml ] || fail "a non-risk label may use any form"

# A risk: key that is not a plain column-0 key fails wherever it is.
refuses "risk key inside another label" 'docs:\n  - changed-files:\n      - any-glob-to-any-file:\n          - docs/**\n  "risk:x":\n    - y\nrisk:high:\n  - changed-files:\n      - any-glob-to-any-file:\n          - pom.xml\n'

# minimatch collapses // and resolves . and .. segments, bash does not: refuse them (exit 2) instead of matching less.
refuses "double slash glob"   "${risk_head}          - 'deploy//**'\n"
refuses "dot-dot glob"        "${risk_head}          - 'src/../pom.xml'\n"
refuses "leading dot-dot glob" "${risk_head}          - '../pom.xml'\n"
refuses "leading dot glob"    "${risk_head}          - ./pom.xml\n"
refuses "inner dot glob"      "${risk_head}          - src/./pom.xml\n"
refuses "trailing dot glob"   "${risk_head}          - src/.\n"
refuses "bare dot glob"       "${risk_head}          - .\n"
refuses "leading slash glob"  "${risk_head}          - /pom.xml\n"
# Dots inside a name are fine.
printf -- "${risk_head}          - .mvn/**\n          - a/..b/c\n          - x/*.sql\n" > "$root/dots.yml"
[ "$(printf '.mvn/w\na/..b/c\nx/y.sql\n' | risky "$root/dots.yml")" = $'.mvn/w\na/..b/c\nx/y.sql' ] || fail "dots inside names are globs"

# YAML allows the whole root mapping to be indented, or a key spelled with an escape, ? or a tag:
# nothing at column 0 must not leave has_risk unset and exit 0 with no output.
refuses "indented root, escaped key"  '  "\\x72isk:high":\n    - changed-files:\n        - any-glob-to-any-file:\n            - pom.xml\n'
refuses "indented root, explicit key" '  ? "risk:high"\n  : - pom.xml\n'
refuses "indented root, tagged key"   '  !!str risk:high:\n    - pom.xml\n'
refuses "indented root, plain key"    '  risk:high:\n    - changed-files:\n        - any-glob-to-any-file:\n            - pom.xml\n'
refuses "indented root after comment" '# top\n\n  other:\n    - x\n'
refuses "explicit key line"           'docs:\n  - x\n  ? "risk:high"\n'
refuses "tag line"                    'docs:\n  - x\n  !!str y\n'
refuses "escaped quoted key"          'docs:\n  - x\n  "\\x72isk": 1\n'

# --- The workflow trusts only the bot's reviews (#401): a text guard over claude-review.yml.
WORKFLOW=${WORKFLOW:-.github/workflows/claude-review.yml}
check_workflow() {   # check_workflow <file>: prints a line for each violation
  local f=$1
  grep -nF 'startswith("**Claude review (")' "$f" | grep -vF 'github-actions[bot]' \
    | sed 's/^/a review is selected without the bot filter: line /' || true
  grep -nE 'grep.*conversation\.txt.*Claude review|Claude review.*conversation\.txt' "$f" \
    | grep -E 'grep' | sed 's/^/conversation.txt is grepped for a review: line /' || true
  grep -qF 'startswith("**Claude review (")' "$f" || echo "the review selection is missing"
}
[ -z "$(check_workflow "$WORKFLOW")" ] || fail "claude-review.yml: $(check_workflow "$WORKFLOW" | tr '\n' ';')"
# The guard itself: a hand-made edit that drops the bot filter, or greps conversation.txt, must fail it.
sed 's/ and \.user\.login == "github-actions\[bot\]"//; s/\.user\.login == "github-actions\[bot\]" and //; s/github-actions\[bot\]/someone/g' "$WORKFLOW" > "$root/no-bot.yml"
[ -n "$(check_workflow "$root/no-bot.yml")" ] || fail "the guard must notice a dropped bot filter"
{ cat "$WORKFLOW"; echo "          grep -q 'Claude review' \"\$RUNNER_TEMP/pr/conversation.txt\""; } > "$root/grep-conv.yml"
[ -n "$(check_workflow "$root/grep-conv.yml")" ] || fail "the guard must notice a grep of conversation.txt"

# The re-check lists the files changed since the last review with -z, so a name that git would
# C-quote (a quote, a backslash, a tab) still matches the files API's raw name.
[ "$(grep -c 'git diff -z --no-renames --name-only' "$WORKFLOW")" -eq 1 ] || fail "the re-check must list changed files with git diff -z"
grep -q 'quotePath' "$WORKFLOW" && fail "core.quotePath does not stop C-quoting of a quote or a backslash: use -z"
repo=$root/quoted-repo
git init -q "$repo"
mkdir -p "$repo/deploy"
printf 'a\n' > "$repo/deploy/update.sh"; git -C "$repo" add -A
git -C "$repo" -c user.email=a@example.com -c user.name=Test commit -q -m one
first=$(git -C "$repo" rev-parse HEAD)
printf 'b\n' > "$repo/deploy/x\"y.sh"; printf 'c\n' > "$repo/deploy/é.sh"; git -C "$repo" add -A
git -C "$repo" -c user.email=a@example.com -c user.name=Test commit -q -m two
printf 'deploy/update.sh\ndeploy/x"y.sh\ndeploy/é.sh\n' > "$root/risky-all.txt"
git -C "$repo" diff -z --no-renames --name-only "$first" HEAD | tr '\0' '\n' > "$root/since.txt"
[ "$(grep -Fx -f "$root/since.txt" "$root/risky-all.txt")" = $'deploy/x"y.sh\ndeploy/é.sh' ] || fail "the re-check must find a file with a quote or non-ASCII byte in its name"

# The real labeler.yml still has globs (the test above would pass vacuously on a broken parser).
[ -n "$(printf 'pom.xml\n' | risky .github/labeler.yml)" ] || fail "the real labeler.yml marks pom.xml risky"
# Every package under src/main/java/finances (except the application class) is risky (#366): a new one
# is a decision for the lead, so the test names the ones that are not and fails on a new one.
for dir in src/main/java/finances/*/; do
  pkg=$(basename "$dir")
  [ -n "$(printf 'src/main/java/finances/%s/X.java\nsrc/test/java/finances/%s/XTest.java\n' "$pkg" "$pkg" | risky .github/labeler.yml)" ] \
    || fail "finances/$pkg matches no risk: glob in labeler.yml (a new package: add it, or say here why not)"
done

if [ "$failures" -ne 0 ]; then
  printf '%s check(s) of risky-files.sh failed\n' "$failures"
  exit 1
fi
echo "risky-files.sh: all checks passed"
