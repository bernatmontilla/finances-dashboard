#!/usr/bin/env bash
# Prints which of the given paths are risky: those that match a glob under a `risk:*` label of a
# labeler.yml (docs/decisions/360-risk-check-certain.md, 401-review-fail-closed.md).
#   usage: risky-files.sh <labeler.yml> < paths, one per line
# The review in CI (.github/workflows/claude-review.yml) uses it to decide whether a PR needs a
# review, which files the risk-checker gets, and whether the review ran it.
#
# It reads only a small allow-list of YAML, and fails (exit 2, message with the line number on
# stderr, nothing on stdout) on anything else, so it never quietly matches less than actions/labeler:
#   column 0       a blank line, a # comment, or a plain label key `name:` (optional comment).
#   anywhere       a line starting (after indentation and an optional quote) with `risk:` must be
#                  such a column-0 key; no line may be indented before the first column-0 key (YAML
#                  allows an indented root mapping), start (after indentation) with `?` or `!`, or
#                  start with a quoted key that has a backslash (an escape can spell `risk:`).
#   in a risk:*    every line is `- changed-files:`, `- any-glob-to-any-file:` or `- <glob>`
#   section        (optional comment); no tabs; the glob may be quoted and has only letters, digits
#                  and . _ - / * ?
# Other labels' sections are skipped unread. `*` matches `/` in bash, so it can match more than
# actions/labeler, never less; a glob with `**/` is refused, because minimatch lets it stand for
# zero folders and bash cannot, and so is one with `//` or a `.` or `..` segment, which minimatch
# normalises and bash does not.
set -euo pipefail

labeler=${1:?usage: risky-files.sh <labeler.yml> < paths}

die() { echo "risky-files.sh: $labeler:$lineno: $1" >&2; exit 2; }

globs=()
in_risk=0
has_risk=0
seen_key=0
lineno=0
key_re='^[A-Za-z0-9_][^[:space:]#"'"'"']*:[[:space:]]*(#.*)?$'          # a plain column-0 key
item_re='^[[:space:]]+-[[:space:]]+([^[:space:]]+)([[:space:]]+#.*)?[[:space:]]*$'   # `- token`
while IFS= read -r line || [[ -n $line ]]; do
  lineno=$((lineno + 1))
  line=${line%$'\r'}
  # YAML reads a lone CR as a line break, `read` does not: it could hide a risk: key (#477).
  [[ $line != *$'\r'* ]] || die "a carriage return inside a line"
  if ((in_risk)) && [[ $line == *$'\t'* ]]; then die "a tab in a risk: section"; fi
  [[ $line =~ ^[[:space:]]*(#.*)?$ ]] && continue                         # blank or comment
  if [[ $line =~ ^[^[:space:]] ]]; then                                  # column 0: a label
    [[ $line =~ $key_re ]] || die "not a plain label key: $line"
    if [[ $line == risk:* ]]; then in_risk=1; has_risk=1; else in_risk=0; fi
    seen_key=1
    continue
  fi
  ((seen_key)) || die "indented content before the first column-0 key: $line"
  if [[ $line =~ ^[[:space:]]*[?!] ]]; then die "a line starting with ? or !: $line"; fi
  if [[ $line =~ ^[[:space:]]*[\"\'].*\\ ]]; then die "a quoted key with a backslash: $line"; fi
  if [[ $line =~ ^[[:space:]]*[\"\']?risk: ]]; then die "a risk: key that is not a plain column-0 key: $line"; fi
  ((in_risk)) || continue
  [[ $line =~ $item_re ]] || die "not understood in a risk: section: $line"
  token=${BASH_REMATCH[1]}
  case $token in
    changed-files:|any-glob-to-any-file:) continue ;;
    *:) die "unsupported key in a risk: section: $token" ;;
  esac
  glob=$token
  if [[ $token =~ ^\"(.*)\"$ || $token =~ ^\'(.*)\'$ ]]; then glob=${BASH_REMATCH[1]}   # YAML quotes
  elif [[ $token == \** ]]; then die "an unquoted glob starting with * is a YAML alias: $token"
  fi
  [[ -n $glob && $glob =~ ^[A-Za-z0-9._/*?-]+$ ]] || die "unsupported character in glob: $token"
  [[ $glob != *'**/'* ]] || die "a glob with **/ cannot be matched like actions/labeler: $token"
  # minimatch collapses // and resolves . and .. segments; bash does not (`/$glob/` catches the ends too).
  [[ /$glob/ != *//* && /$glob/ != */./* && /$glob/ != */../* ]] || die "a glob with //, a . or a .. segment: $token"
  globs+=("$glob")
done < "$labeler"

# A labeler.yml that has a risk: key but yields no globs is not understood: fail, never fail open.
if ((has_risk)) && ((${#globs[@]} == 0)); then
  lineno=0; die "no globs found under risk:"
fi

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
