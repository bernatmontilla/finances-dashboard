# 463: a notification leaves the amount out when any part of the figure is stale

Follow-up of the review of #442 (#320). Owner decision (2026-12-04).

## Decision

With *include amounts and names* on, `FREE_TO_SPEND_LOW`, `FORECAST_LOW` and `BUDGET_PASSED` used to add an amount without its age (hard
rule 9). Now a message whose figure has any stale part carries no amount, whatever the switch says, and ends with
`notification.staleFigure` ("Some of the numbers behind this may be out of date; open the app to check."). When every part is fresh the
message is as before. With the switch off nothing changes except that the sentence is added when stale.

- The warning is still sent: the threshold was crossed by what the app knows. The subject (episode or month) is unchanged, so a figure
  that turns fresh later does not send the message again.
- The age is not added as text; the amount is left out instead.
- Nothing new is stored, no migration, nothing new is logged.

## Where "stale" comes from (one rule, not two)

The rule the pages use now lives in `FreshnessService`, and the pages delegate to it:

| Fact | Stale when | Same as |
|---|---|---|
| free to spend | `BuildUp.Result.isStale()` of the private number | the overview card |
| forecast | `Estimate.startStale()`, or an account of its basis is stale | `ForecastViews.Page.isStale()` |
| passed budgets | an account of the month's basis is stale | the budgets page |

- `FreshnessService.staleOfAll()` and `staleOfBasis()` moved from `FixedCostViews.staleOfAll` / `BudgetViews.staleOf`, which now only call
  them (their callers are unchanged). `FreshnessService.firstStale(basis, stale)` replaces the same loop in `FixedCostViews.basis` and
  `IncomeViews.basis`.
- `MoneyWarningNotifier.PassedBudget`, `Figure` and `Forecast` got a `stale` component; `MoneyWarningFacts` takes the `FreshnessService`.
- Staleness is read at the moment of the check, so every budget of the month shares one flag (the month's basis).

## Differences from the spec

None. No existing assertion changed; the existing tests only got the new constructor and builder arguments (`stale` = false).
