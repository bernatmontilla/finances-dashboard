#!/usr/bin/env bash
# Exits 0 when the execution log of anthropics/claude-code-action (its `execution_file` output)
# shows that a `risk-checker` subagent was called and gave an answer; exits 1 otherwise (also when
# the file is missing or cannot be read), so the review can never trust only the "risk-checker:"
# line that the model writes itself (docs/decisions/394-risk-checker-in-the-log.md).
#   usage: risk-checker-ran.sh <execution_file>
# The log is a JSON array of the SDK's messages (or one JSON value per line). A call is a tool_use
# block of the tool Task or Agent whose input.subagent_type is risk-checker and that does not set
# input.run_in_background (a background call is answered at once with "launched", not with the
# review: #595); its answer is a tool_result block with the same id that is not an error.
set -euo pipefail

file=${1:?usage: risk-checker-ran.sh <execution_file>}
[[ -s $file ]] || { echo "risk-checker-ran.sh: $file is missing or empty" >&2; exit 1; }

jq -s -e '
  [ .[] | if type == "array" then .[] else . end
    | (.message.content? // empty) | if type == "array" then .[] else empty end ] as $blocks
  | [ $blocks[]
      | select(.type? == "tool_use" and (.name == "Task" or .name == "Agent")
               and (.input.subagent_type? == "risk-checker")
               and ((.input.run_in_background? // false) | not)) | .id | select(. != null) ] as $calls
  | any($blocks[]; .type? == "tool_result" and ((.is_error? // false) | not)
                   and (.tool_use_id as $id | $calls | index($id) != null))
' "$file" > /dev/null
