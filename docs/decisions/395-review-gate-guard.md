# Guard: claude-review.yml keeps the risk-checker gate (#395, M7 bundle #555)

- `GuardTest.theReviewWorkflowKeepsTheRiskCheckerGate` reads the workflow without its comments and
  checks that the post step has the `grep -q '^risk-checker:'` test on `review.md`, only for a
  `RISKY_COUNT` other than 0 (the step output of the gather step), that it ends the step with
  `exit 1`, and that it comes before the review is posted. Dropping or moving the gate fails the build.
- Left out: running the workflow (needs GitHub); #394 checks from the execution log that the
  subagent really ran.
