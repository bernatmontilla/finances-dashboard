# A PR with 3000 or more changed files counts as risky (#473, M7 bundle #555)

- Why: the pull-request files API returns at most 3000 files. `actions/labeler` (auto-merge, PR
  labels) and the review's skip step read only that list, so a PR that adds 3000 harmless files
  sorting before a migration may never have the migration seen. Owner decision (planning round 5):
  build the hold.
- `auto-merge.yml`: the merge step reads `changed_files` (a count the PR API always gives) and does
  not merge when it is 3000 or more, or is not a number. The PR waits for the owner like any risky one.
- `claude-review.yml`: the skip step reads the same count and never skips such a PR (step output
  `big`). The gather step then adds a `#` note to `risky-files.txt` saying the list is incomplete and
  adds one to `risky_count`, so the post step still requires the `risk-checker:` line.
- The prompt tells the model to run the risk-checker when the note is there, so the post step's requirement can be met.
- Guard: `GuardTest.aPullRequestWithManyChangedFilesCountsAsRisky` checks both workflows keep the
  `.changed_files` read and the `>= 3000` test.
- Left out: listing the missing files (the diff of a PR that size does not load either).
