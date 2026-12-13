# Next

The short list every session starts from. Keep it under a screen: when something is done, delete
the line; history goes into the PR and its `docs/decisions/` file, not here. The lead keeps this
file current; feature PRs never edit it.

_Last updated: planning round 9 (M11 planned)_

## Now
1. M11 clear at a glance: plan #732, ten rows (#722 to #731), one pull request each, `Parallel: 2`.
   The new look and menu first (#722, #723), then the pages. The choices:
   `docs/decisions/plan-round-9.md`; the design: `docs/product/DESIGN.md`.

## Waiting on the owner
- Start M11: add the label `plan` to #732 and `idea` to #722.
- Merge the risky pull requests as they become ready, or leave it to the lead (the owner's
  instruction of 2026-12-05: the lead merges what passes the gate).
- The acceptance checks of M3 to M10 in `docs/product/ROADMAP.md`, on a running installation; what
  they turn up becomes issues for M12.
- An endpoint in the bookkeeping tool that follows `docs/contracts/private-expenses-source.md`,
  to try private expenses for real.
- An endpoint in the bookkeeping tool that follows
  `docs/contracts/business-fixed-costs-source.md`, to try business fixed costs for real.
- The startup error of the PR-labels run on GitHub's run page, for #427 (the REST API does not
  return it).
- An ntfy topic URL (self-hosted or public) for the installation, to try the notifications for
  real; they are built and tested against a fake server without one.
