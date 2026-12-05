# The review checks the execution log for the risk-checker (#394, M7 bundle #555)

- Why: the post step only checked that `review.md` has a `risk-checker:` line, which the model writes
  itself. It could write the line without calling the subagent.
- `.github/scripts/risk-checker-ran.sh <execution_file>` reads the log that `anthropics/claude-code-action`
  gives as its `execution_file` output (a JSON array of SDK messages; one value per line is read too)
  and exits 0 only when a `tool_use` block of the tool `Task` or `Agent` with `input.subagent_type`
  `risk-checker` has a matching `tool_result` that is not an error. A missing, empty or unreadable
  file, text that only says "risk-checker", another subagent, an unanswered call or an error answer
  all fail, so the check fails closed.
- `claude-review.yml`: the Claude step has `id: claude`; the post step gets `EXECUTION_FILE` from its
  output and, for a `RISKY_COUNT` other than 0, runs the script after the `risk-checker:` line test and
  before anything is posted. The labels `re-check` and `ready-to-merge` are already removed by then.
- Test: `scripts/dev/test-risk-checker-ran.sh` (run by `build.sh`) with fixture logs for each case
  above, and a text guard that the workflow passes the file and runs the script.
- Not verified on GitHub: the action refuses to run on a PR that changes its own workflow, so the
  log format is taken from the action's documented output and the SDK message shape, not from a run.
  If the format differs, every risky review fails closed (no post, the error says why) and nothing
  merges on it; the fix is in the jq filter. Check the first risky PR after the merge.
- The post step fetches the script from the base branch (`contents/...?ref=$BASE`) and runs that copy, never the checkout: the model has `Write` and runs before the post step, so a copy at the PR head could have been replaced. Until the script is on main (this PR's own merge) a review cannot run it and fails closed with a message; the Claude review cannot run on this PR anyway (it changes its own workflow).
- A call and an answer that both lack an id are not a pair (`select(. != null)`).
- A background call does not count (#595): with `input.run_in_background` true, Claude Code answers at once with a successful "launched" result, so the model could write the `risk-checker:` line and pass without waiting for the real answer. `risk-checker-ran.sh` leaves such a call out of its calls (`and ((.input.run_in_background? // false) | not)`); `run_in_background` false or absent counts as before. Fixtures in `scripts/dev/test-risk-checker-ran.sh`: a background `Task` and a background `Agent` call with a successful launch result fail, a call with `run_in_background` false passes. Auto-merge never merges a `risk:*` PR, so no merge depended on this alone; the owner's merge rule still applies.
