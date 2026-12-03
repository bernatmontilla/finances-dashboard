# One risk check per pull request, in CI

- Decision (owner, 2026-12-01): the Opus `risk-checker` runs once per risky pull request, in the
  review in CI (`.github/workflows/claude-review.yml`), and no longer also in the builder's own
  review before it marks the PR ready.
- Why: every PR with a `risk:*` label got the same Opus check twice, once from the worker (or
  `/drain`) and once in CI, on nearly the same diff. During M6 every row is risky, so that was one
  extra Opus run per row, against the subscription's weekly limit.
- What stays: the CI review still hands the risky files to the `risk-checker` and blocks on what it
  finds (`changes-requested`). The worker still runs `reviewer` (Sonnet) and `ui-checker`, and its
  local build is still the gate before a PR is marked ready. Intake stays on Opus.
- Cost: a problem only the risk-checker finds now shows up after the PR is ready, as a
  `changes-requested` round (one Sonnet session), not before it.
- Changed: `.claude/agents/worker.md` (step 6), `.claude/agents/reviewer.md` (step 3),
  `.claude/skills/drain/SKILL.md`, `.github/pull_request_template.md`, `AGENTS.md` (*Roles*),
  `docs/workflow.md` (step 4), `docs/cloud-environment.md` (*Models*).

- Update (#360): a re-check after a fix in a risky file runs the risk-checker again, on the risky
  files changed since the last reviewed commit (`360-risk-check-certain.md`).
