#!/usr/bin/env bash
# Prints which of the given paths are risky: those that match a glob under a `risk:*` label of a
# labeler.yml (docs/decisions/360-risk-check-certain.md).
#   usage: risky-files.sh <labeler.yml> < paths, one per line
# The review in CI (.github/workflows/claude-review.yml) uses it to decide whether a PR needs a
# review, which files the risk-checker gets, and whether the review ran it. Bash's `*` also
# matches `/`, so this can only match more than actions/labeler does, never less.
set -euo pipefail

labeler=${1:?usage: risky-files.sh <labeler.yml> < paths}

globs=()
in_risk=0
while IFS= read -r line || [[ -n $line ]]; do
  line=${line%$'\r'}
  if [[ $line =~ ^[^[:space:]#-][^[:space:]]*:[[:space:]]*$ ]]; then   # a top-level key: a label
    [[ $line == risk:* ]] && in_risk=1 || in_risk=0
  elif ((in_risk)) && [[ $line =~ ^[[:space:]]+-[[:space:]]+([^[:space:]#]+)[[:space:]]*(#.*)?$ ]]; then
    glob=${BASH_REMATCH[1]}
    [[ $glob == *: ]] && continue                                       # a key, not a glob
    globs+=("$glob")
  fi
done < "$labeler"

while IFS= read -r path || [[ -n $path ]]; do
  [[ -n $path ]] || continue
  for glob in ${globs[@]+"${globs[@]}"}; do
    # shellcheck disable=SC2053  # the glob is meant as a pattern
    if [[ $path == $glob ]]; then
      printf '%s\n' "$path"
      break
    fi
  done
done
