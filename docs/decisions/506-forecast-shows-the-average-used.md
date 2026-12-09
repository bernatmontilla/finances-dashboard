# 506: the forecast page shows the average it uses per category without a budget

Part of bundle #634 (M8). Left out of #207.

## Decision

- Where: the forecast page, in a section *Spending without a budget* under the periods, with the details folded (number first, details
  folded). The forecast is the only place that *uses* the average, with its own rules (no transfers, no fixed-cost payments, only the
  counted accounts, #207 and #504), so the figure shown is exactly the one it spends and cannot differ from the monthly review's
  plain average. The budgets page and the monthly review are unchanged.
- What: one line per category, *Eating out: €100.00 a month*, and spending without a category as *No category*, last. Only a category
  whose average the forecast spends in at least one month (not budgeted this month, or not budgeted in some month ahead) and whose
  average is above zero. A budgeted category and one with an average of nothing are not listed.
- The intro says over how many full months the average was taken. `ForecastService.Estimate.notes().averages()` carries the lines;
  `averageEvents` returns them from the same loop that spreads them, so the list cannot disagree with the events.
- The warning of #505 sits in the same section, above the folded list.

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.
