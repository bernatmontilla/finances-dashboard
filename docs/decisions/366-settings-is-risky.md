# `finances/settings/**` is a risk:high path (#366, M7 bundle #555)

- Owner decision (planning round 5): yes. `finances.settings` (the theme setting and what comes after
  it) is read by every page and is written from a form, so a change there gets the CI review.
- `labeler.yml` gets `src/*/java/finances/settings/**` next to the other packages.
- `scripts/dev/test-risky-files.sh` now checks that every package under `src/main/java/finances`
  matches a `risk:*` glob of the real `labeler.yml`, so a new package is never risk-free by
  forgetting. A package that should not be risky needs a line in that test saying why.
- Hard rule 5 (`.github/`): this is the issue about it.
