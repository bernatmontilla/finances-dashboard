# 208: the forecast takes a budget's fixed costs out of the budget

## What was decided

- **Problem.** A private fixed cost in the category of a budget left once as a fixed-cost event and a second time inside that budget's
  everyday spread. Now the budget's spread of a month shrinks by the fixed-cost charges of its category that the forecast counts in that month.
  The fixed-cost event never changes (full amount, own line); only the spread shrinks, never below zero.
- **Only what the forecast counts.** `ForecastService.fixedCostEvents` returns the charges it turned into a `FIXED_COST` event (so not a fixed
  cost of an account that is not counted) and `estimate` hands them to `budgetEvents`. There is no second schedule calculation: the status
  (paid, skipped, paused, ended, quarterly months) is `FixedCostService.chargesToCome`'s.
- **This month.** spread = `max(0, limit - spent - charges)`; `charges` are the kept charges whose event falls in this month, a late charge
  (counted today) included. A paid charge is in `spent` and is not an event, so it is never taken out twice.
- **Later months.** spread = `max(0, limit - charges due in that month)`.
- **Same category** is compared by category id (`FixedCost.categoryId()` against `BudgetRow.category().id()`).
- **Why not `BudgetRow.committedCents()` (#194).** It is the committed figure of this month, but it is not the forecast's rule: it also counts a
  fixed cost that leaves from an account the forecast does not count (savings) and does not exist for later months. So the forecast sums its
  own kept charges, in one place for every month.
- **Overflow.** Sums use `Math.*Exact`; a sum that does not fit ends in the existing `TOO_LARGE` path. Nothing is stored or logged.
- **Page.** Only the sentence `forecast.assumed.budgets` changes: it no longer says a fixed cost is counted twice and says a budget's fixed
  costs are taken out of it. No new line; the lines still add up to the end balance.

## Existing assertions

No existing assertion changed: none pinned the double-counted figure.

## Left out

A charge overdue in the fixed-cost list but already booked as a transaction that was never matched can still be counted twice (matching
question for fixed costs, not the forecast); showing how much of a budget its fixed costs took (issues #383 and #384).
