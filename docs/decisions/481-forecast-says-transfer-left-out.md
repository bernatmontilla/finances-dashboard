# 481: the forecast page names the fixed costs it left out because they only move money between counted accounts

Part of bundle #634 (M8). Left out of #453.

## Decision

- After #453 the forecast gives no event to a fixed cost that only moves money between accounts it counts. The page now says so: one
  visible line under the periods, *Left out of the forecast, because they only move money between accounts of this balance: A, B.*
  (`forecast.leftOut`), with the names of those fixed costs, alphabetical. It is a line, not a folded detail, because it explains why a
  fixed cost the owner knows about is missing from the lines.
- Which ones: the fixed costs `fixedCostEvents` already leaves out for that reason (`FixedCostService.transfersWithin`) and that have a
  charge still to come in the forecast's reach. A paid, skipped, paused or ended one has none and is not named. Nothing new is worked
  out: the names are collected where the decision is taken, so the line cannot disagree with the lines.
- `ForecastService.Estimate` carries them in a new component `notes` (`Notes`), which #505 and #506 extend; the older constructors give
  `Notes.NONE`.
- No amount in the line, no new route, nothing stored, nothing logged.

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.
