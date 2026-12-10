# #576 Yearly review: link a source's year figure to its payments

Part of the M8 bundle #639. Left out of #248 (`248-income-source-filter.md`). The owner's answer is on the issue (planning round 6,
`plan-round-6.md`): the link filters by income source and booking year, and the page says a payment booked in another year may be missing.

## Decisions

- **The link:** each source of *Income per source* gets *Show the payments*, to `/transactions?from=…&to=…&income=<id>` (scope not set: the
  income filter already means the source's own rows). The dates are the months the review counts, first day of the first to last day of the last,
  exactly what the category links of the same page use, so a full year is 1 January to 31 December.
- **The disagreement is named, not hidden:** the year figure counts a payment for the month it is *meant for* (`IncomeMonth`), the page lists by
  *booking date*. A line under the list says so: a payment booked in another year may be missing from the list, or one meant for another year may be in
  it. The figure and the list are never forced to agree by moving a date.
- **No link for the source the dashboard keeps itself** (it has no payer rows; the transactions page refuses it). `YearlyReview.SourceFacts` and
  `SourceLine` get an `id`, 0 for none; the old constructors stay, so every existing call is unchanged.
- **No change to the figures** and no new calculation.

## Left out

*Other income* as a choice of the income filter: the owner's answer covers only the link. It needs its own rule in `IncomeService` (a categorised
incoming row is a refund, not income, rule 1 of #120) and the question of what the filter lists is not answered, so it is filed as #671.

## Assertions

No existing assertion was changed.
