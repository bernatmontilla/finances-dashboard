# 207: the forecast adds the average spending of categories without a budget

## What was decided

- **Problem.** The forecast (#122) left out everyday spending in categories without a budget, so the lowest expected balance came out too
  high. Planning round 5 decided to add it from the average.
- **Which categories.** Those of `BudgetService.month(thisMonth).available()` (active, private or both scopes, no budget this month) and
  spending without a category. A category with a budget keeps its budget spread and gets no average; an archived one gets none.
- **Which months.** `n = MonthlyReview.averageMonths(thisMonth, historyStart)`, 0 to 12 full months before this one: the n of the monthly
  review and the runway, so the figures agree. With `n = 0` there is no average and the page says so (`forecast.assumed.average.none`).
  The average is `MonthlyReview.average(sum, n)`; below zero (refunds larger than spending) counts as nothing.
- **What the average leaves out.** `SpendingService` already leaves out transfers and income rows. New: an overload
  `spending(from, to, leaveOut)` that drops rows by transaction id (every part of a split row), and `FixedCostService.matchedTransactions()`,
  the matches whose month was not unticked ("a match that was not unticked means paid"). So a fixed-cost payment is a fixed-cost event and is
  not in an average as well. A match the owner unticked is ordinary spending again. SpendingService stays the one calculation of spending.
- **Spread** as a budget's: this month `max(0, average - spent this month)` over the days from today, the whole average over every day of
  each of the next three months. New `Forecast.Kind.AVERAGE` (last, so existing lines keep their order); `Forecast.lines` makes one line per
  label and kind, so a budget and an average of the same name stay two lines.
- **No category.** Event labels cannot be null, so its label is the empty string (no category name can be empty, `CategoryService.cleanName`);
  `ForecastViews` marks the line and the template shows `forecast.noCategory`.
- **Age and stale.** No new rule: the average rests on transactions, which the page's `basis` already dates and marks stale.
- **Overflow.** Sums use `Math.*Exact`; a sum that does not fit ends in the existing `TOO_LARGE` path.
- **Page.** `Estimate` carries `averageMonths`; the assumptions say how many months, or that there is no history. Nothing is stored, no
  migration, no property, no route, nothing logged.

## Changed assertions

None changed. Existing forecast tests book only in the current month (no full month of history), so they have no average.

## Left out (filed)

#504 (a booked but unmatched fixed-cost payment still counts in the average), #505 (warn that the averaged months may be incomplete),
#506 (show the average used per category).
