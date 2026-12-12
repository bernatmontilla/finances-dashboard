# Next

The short list every session starts from. Keep it under a screen: when something is done, delete
the line; history goes into the PR and its `docs/decisions/` file, not here. The lead keeps this
file current; feature PRs never edit it.

_Last updated: planning round 8 (M10 planned)_

## Now
1. M10 every page reads right: plan #714, two rows: #703 (the age line's basis) and the bundle
   #713 (four page fixes), `Parallel: 2`. The choices: `docs/decisions/plan-round-8.md`.

## Waiting on the owner
- Merge the risky pull requests as they become ready, or leave it to the lead (the owner's
  instruction of 2026-12-05: the lead merges what passes the gate).
- The acceptance checks of M3 to M9 in `docs/product/ROADMAP.md`, on a running installation; what
  they turn up becomes issues for M11.
- An endpoint in the bookkeeping tool that follows `docs/contracts/private-expenses-source.md`,
  to try private expenses for real.
- An endpoint in the bookkeeping tool that follows
  `docs/contracts/business-fixed-costs-source.md`, to try business fixed costs for real.
- The startup error of the PR-labels run on GitHub's run page, for #427 (the REST API does not
  return it).
- An ntfy topic URL (self-hosted or public) for the installation, to try the notifications for
  real; they are built and tested against a fake server without one.
