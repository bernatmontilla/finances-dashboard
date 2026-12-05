#!/usr/bin/env bash
# Exercises .github/scripts/risk-checker-ran.sh against fixture execution logs (#394).
# Run by scripts/dev/build.sh, so CI runs it. Fictional content only.
set -euo pipefail
cd "$(dirname "$0")/../.."
CHECK="$PWD/.github/scripts/risk-checker-ran.sh"

root=$(mktemp -d)
trap 'rm -rf -- "$root"' EXIT
failures=0
fail() { printf 'FAIL: %s\n' "$*"; failures=$((failures + 1)); }

call() {   # call <tool name> <subagent type> <id>: an assistant message with one tool_use block
  printf '{"type":"assistant","message":{"content":[{"type":"tool_use","id":"%s","name":"%s","input":{"subagent_type":"%s","prompt":"check"}}]}}' "$3" "$1" "$2"
}
answer() {   # answer <id> <is_error>: a user message with the matching tool_result block
  printf '{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"%s","is_error":%s,"content":"Looks fine"}]}}' "$1" "$2"
}
ran()    { bash "$CHECK" "$1" 2>/dev/null; }

# A call with an answer counts, whatever the tool is called (Task or Agent), as an array or as lines.
printf '[%s,%s]' "$(call Task risk-checker t1)" "$(answer t1 false)" > "$root/task.json"
ran "$root/task.json" || fail "a Task call of the risk-checker with an answer must count"
printf '[%s,%s]' "$(call Agent risk-checker t1)" "$(answer t1 false)" > "$root/agent.json"
ran "$root/agent.json" || fail "an Agent call of the risk-checker with an answer must count"
printf '%s\n%s\n' "$(call Task risk-checker t1)" "$(answer t1 false)" > "$root/lines.json"
ran "$root/lines.json" || fail "a log of one JSON value per line must count"
printf '[%s,%s,%s,%s]' "$(call Task reviewer r1)" "$(answer r1 false)" "$(call Task risk-checker t2)" "$(answer t2 false)" > "$root/two.json"
ran "$root/two.json" || fail "the risk-checker after another subagent must count"

# Everything else fails closed.
printf '[%s,%s]' "$(call Task reviewer r1)" "$(answer r1 false)" > "$root/other.json"
ran "$root/other.json" && fail "another subagent must not count"
printf '[%s]' "$(call Task risk-checker t1)" > "$root/noanswer.json"
ran "$root/noanswer.json" && fail "a call without an answer must not count"
printf '[%s,%s]' "$(call Task risk-checker t1)" "$(answer t1 true)" > "$root/error.json"
ran "$root/error.json" && fail "a call whose answer is an error must not count"
printf '[%s,%s]' "$(call Task risk-checker t1)" "$(answer t9 false)" > "$root/otherid.json"
ran "$root/otherid.json" && fail "an answer to another call must not count"
printf '[%s,%s]' "$(call Read risk-checker t1)" "$(answer t1 false)" > "$root/readtool.json"
ran "$root/readtool.json" && fail "a tool that is not Task or Agent must not count"
printf '[{"type":"assistant","message":{"content":[{"type":"text","text":"risk-checker: fine"}]}}]' > "$root/text.json"
ran "$root/text.json" && fail "text that only says risk-checker must not count"
printf '[]' > "$root/emptylist.json"
ran "$root/emptylist.json" && fail "an empty log must not count"
: > "$root/empty.json"
ran "$root/empty.json" && fail "an empty file must not count"
ran "$root/missing.json" && fail "a missing file must not count"
printf 'not json' > "$root/garbage.json"
ran "$root/garbage.json" && fail "a file that is not JSON must not count"

# A call started in the background is answered at once with "launched", not with the review: it must
# not count; one with run_in_background false still does (#595).
printf '[{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t1","name":"Task","input":{"subagent_type":"risk-checker","prompt":"check","run_in_background":true}}]}},%s]' "$(answer t1 false)" > "$root/background.json"
ran "$root/background.json" && fail "a background call of the risk-checker must not count"
printf '[{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t1","name":"Agent","input":{"subagent_type":"risk-checker","prompt":"check","run_in_background":true}}]}},%s]' "$(answer t1 false)" > "$root/background-agent.json"
ran "$root/background-agent.json" && fail "a background Agent call of the risk-checker must not count"
printf '[{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t1","name":"Task","input":{"subagent_type":"risk-checker","prompt":"check","run_in_background":false}}]}},%s]' "$(answer t1 false)" > "$root/foreground.json"
ran "$root/foreground.json" || fail "a call with run_in_background false must count"

# A call and an answer that both lack an id are not a pair.
printf '[{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Task","input":{"subagent_type":"risk-checker"}}]}},{"type":"user","message":{"content":[{"type":"tool_result","content":"ok"}]}}]' > "$root/noid.json"
ran "$root/noid.json" && fail "a call and an answer without ids must not count"

# The workflow gives the post step the log, and the post step runs this script (text guard).
WORKFLOW=.github/workflows/claude-review.yml
grep -qF 'steps.claude.outputs.execution_file' "$WORKFLOW" || fail "claude-review.yml must pass the execution_file to the post step"
grep -qF 'risk-checker-ran.sh' "$WORKFLOW" || fail "claude-review.yml must run risk-checker-ran.sh"
grep -qF 'contents/.github/scripts/risk-checker-ran.sh?ref=$BASE' "$WORKFLOW" || fail "claude-review.yml must fetch risk-checker-ran.sh from the base branch, not run the copy the model could write"

if [ "$failures" -ne 0 ]; then
  printf '%s check(s) of risk-checker-ran.sh failed\n' "$failures"
  exit 1
fi
echo "risk-checker-ran.sh: all checks passed"
