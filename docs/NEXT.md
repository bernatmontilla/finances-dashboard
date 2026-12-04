# Next

The short list every session starts from. Keep it under a screen: when something is done, delete
the line; history goes into the PR and its `docs/decisions/` file, not here. The lead keeps this
file current; feature PRs never edit it.

_Last updated: planning round 5 (M7 planned)_

## Now
1. M6 simple and clear: plan #323, its last rows (#316 settings and forms, then #347, #156, #317;
   #401 the CI review matcher).
2. M7 everything in place: one plan with five lanes (finish M6 everywhere, faster daily use, wealth
   deeper, the business side, CI and tooling), `Parallel: 6`, beside the last M6 rows; rows on the
   pages M6 still restyles wait for them. The owner's answers: `docs/decisions/plan-round-5.md`.

## Waiting on the owner
- Merge the risky pull requests as they become ready (every M6 row is risky).
- The acceptance checks of M3 to M6 in `docs/product/ROADMAP.md`, on a running installation; what
  they turn up becomes issues for M7 or later.
- An endpoint in the bookkeeping tool that follows `docs/contracts/private-expenses-source.md`,
  to try private expenses for real.
- The startup error of the PR-labels run on GitHub's run page, for #427 (the REST API does not
  return it).
- An endpoint in the bookkeeping tool for business fixed costs, once
  `docs/contracts/business-fixed-costs-source.md` exists (#175), to try them for real.
- An ntfy topic URL (self-hosted or public) for the installation, before the M6 notification rows
  can be tried for real; they are built and tested against a fake server without one.
