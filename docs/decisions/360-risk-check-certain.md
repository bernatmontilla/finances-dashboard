# The review in CI is certain to run the risk-checker (#360)

- Why: since #356 (`process-one-risk-check.md`) the Opus `risk-checker` runs only in the review in
  CI. Three holes let a risky PR through without it: a full review that skipped the subagent could
  still write PASS and get `ready-to-merge`; a re-check never ran it; and a PR opened as ready could
  be skipped because the review read the labels before the labeler had set `risk:high`.
- One matcher, `.github/scripts/risky-files.sh`: reads the globs under `risk:*` in a `labeler.yml`
  and prints the paths that match. Tested by `scripts/dev/test-risky-files.sh` (run by `build.sh`).
  Bash `*` also matches `/`, so it can match more than `actions/labeler`, never less.
- Which `labeler.yml`: the base branch's, like `auto-merge.yml`, so a PR cannot loosen the globs it
  is judged by. The script itself runs from the PR head; accepted, because it is under `.github/**`
  and auto-merge still holds any PR that main's labeler marks risky.
- Changed files come from the pull request files API, with `previous_filename` too, so a file moved
  out of a risky path still counts (a deviation from `gh pr diff --name-only` in the spec).
- Skip step: skip only with no `risk:*` label and no risky changed file. A label the owner adds by
  hand still starts a review. No waiting for the labeler.
- `risky-files.txt` is the list the model gets and the list the post step gates on. Full mode: all
  risky files of the PR. Recheck: those that also differ between the commit of the newest Claude
  review and the head (tree diff, so it works after a rebase); if that commit cannot be fetched,
  all of them, with a `#` note line. Lines starting with `#` are notes.
- Post step: a non-empty list (or a missing one) and no `risk-checker:` line in `review.md` is an
  error like an unfinished review: nothing is posted and no label changes. It still removes
  `re-check` first, as before.
- The review is posted with `commit_id` set to the commit that was checked out, not the head at
  posting time, because a push during the run does not cancel it and a re-check diffs from that
  commit. The matcher fails (exit 2) on a quoted-or-brace glob it cannot match and on a `risk:`
  key with no globs, so the skip step never quietly goes back to label-only; YAML quotes are stripped.
- Left out: checking from the action's execution log that the subagent really ran (#394), a guard
  test for the gate (#395). The gate trusts the line the model writes; it catches a skipped
  subagent, not a model that lies.
- Cost: a re-check after a fix in a risky file now costs one Opus run, only for the files changed
  since the last review.
