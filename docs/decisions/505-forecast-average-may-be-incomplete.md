# 505: the forecast warns that the months behind the average may be incomplete

Part of bundle #634 (M8). Left out of #207.

## Decision

- The same reasons as runway, from the same code: `MonthlyReviewService.averageGaps(thisMonth, n, basis)` (moved out of `RunwayService`,
  which now calls it) asks `MonthlyReview.gaps` for the months of the average and keeps the two reasons that are not a stale account
  (a latest delivery before the end of the last month, never a delivery, a first transaction after the first whole month of the average;
  the first month of the history may be partial). The stale accounts keep their own mark on the page.
- `ForecastService.Estimate.notes().gaps()` carries them, only when the average rests on at least one full month (`averageMonths > 0`):
  with no average there is nothing to be too low. The accounts are those of `budgets.basis()`, as for runway and the budgets page.
- The page shows a warning block (a notice, not a folded detail: a wrong figure is the thing to know first) with the words of the runway
  gaps (`runway.gap.*`, written for "the months of the average") and a new intro, *These averages may be too low, so the forecast may be
  too optimistic* (`forecast.gap.intro`). `RunwayViews.gap` is package-visible for it.
- The forecast figures do not change; the warning only says how far to trust the averaged part.

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.
