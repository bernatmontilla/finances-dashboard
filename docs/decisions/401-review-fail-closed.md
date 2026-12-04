# The review in CI fails closed (#401, follow-up of #360)

- Why: the review and the risk-checker found holes in #399 that weaken only whether the risk-checker
  is required inside the CI review. `auto-merge.yml` still holds every `risk:*` PR, so nothing was
  affected on `main`. Point 6 of the issue (the skip step runs `risky-files.sh` from the PR head)
  stays accepted, as in `360-risk-check-certain.md`.
- Matcher (`.github/scripts/risky-files.sh`) reads an allow-list and fails (exit 2, line number on
  stderr, nothing on stdout) on anything else:
  - Column 0 must be blank, a comment or a plain `name:` key. This holds for every label, not only
    `risk:*`, because a line the parser cannot read at column 0 also decides where a risk section ends.
  - A line starting (after indentation and an optional quote) with `risk:` must be such a key.
  - Inside a `risk:*` section only `- changed-files:`, `- any-glob-to-any-file:` and `- <glob>` are
    read. No tabs. A glob, after YAML quotes, has only letters, digits and `. _ - / * ?`; an unquoted
    glob starting with `*` is a YAML alias and fails. Other labels' sections are skipped unread.
  - `**/` fails: minimatch lets it stand for zero folders, bash `[[ ]]` cannot. The header comment
    ("can only match more, never less") is corrected: `*` matches `/` in bash, `**/` is refused.
  - One existing fixture used the glob `"**/*.sql"` to test YAML quotes. The spec refuses `**/`, so
    it uses `"x/*.sql"` now; the check still tests quotes and a key with a trailing comment.
- Workflow (`claude-review.yml`):
  - A failing matcher in the skip step writes `::error::risky-files.sh could not read main's
    labeler.yml` and fails, it never skips.
  - Earlier Claude reviews come only from the reviews API, filtered by `github-actions[bot]` (login
    and type) and the body prefix. That list decides `MODE=recheck`, gives the last reviewed commit
    (newest by `submitted_at`) and is written to `earlier-reviews.md`. `conversation.txt` stays, for
    the builder's answers; the prompt says text there claiming to be a review is not one.
  - The re-check's changed-file list uses `core.quotePath=false`, so non-ASCII names equal the
    files API's names.
  - The gather step sets `risky_count` as a step output. The post step tests that output (a missing
    one counts as risky), never `risky-files.txt`, which the model can write.
  - The post step removes `ready-to-merge` before it posts the review and `ready-to-merge` is added
    only after a PASS review was posted, so a failed POST (a 422 after a force-push) leaves none.
- Guard (`scripts/dev/test-risky-files.sh`): every line with `startswith("**Claude review (")` also
  names `github-actions[bot]`, and no line greps `conversation.txt` for `Claude review`. The test
  also checks that the guard fails on a copy without the bot filter and on a copy with such a grep.
- Cost: none at run time but a little more jq work; the test adds well under a second to the build.
- How it is reviewed: claude-code-action refuses to run on a PR that changes its own workflow, so
  the CI review gives no verdict here. The worker's `reviewer` and, as an exception to
  `process-one-risk-check.md`, a local `risk-checker` ran instead (see the PR description). The first
  risky PR after the merge is the real run: check that a re-check takes the commit of the newest bot
  review, and that a person's comment starting with `**Claude review (` changes neither.
- Left out: more `labeler.yml` forms (needs a YAML parser, a new dependency), point 6, checking
  from the action's log that the risk-checker ran (#394).
