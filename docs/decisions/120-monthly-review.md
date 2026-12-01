# 120: the monthly review

## Rule 1 (lead decision, word for word)

**An incoming private transaction counts exactly once.** When the income page counts it for an income source (linked by hand or by payer),
it is income and is left out of category spending, whatever its category. Otherwise, when it has a category or a split, it is a refund
that lowers that category's spending and is not income (for example a refund of 12.34 from Corner Grocery under Groceries). With neither,
it is "other income". Change the income page's "other income" the same way so both pages agree, and say so in the PR, because it changes
what #118 does. A category used for unlinked income may then show negative spending; that is accepted and shown as such.

Rows on the `bookkeeping` account are never income (#170): an uncategorised positive one is a refund in "no category".

## What changed for what already existed

- **The income page (#118)**: `IncomeService.month` leaves out an incoming row that counts for no source and has a split or a category
  (`coalesce(hand choice, rule_category_id)`). It is neither in `other`, nor in `otherTotal`, nor in `allIncome`. A row linked to a source
  stays in the source, whatever its category. A hand "not income of this source" choice does not make a categorised row income. The texts
  `income.intro` and `income.other.note` say so.
- **The budgets page (#119)**: `BudgetService.spent` now delegates to `SpendingService`, so a refund still lowers a category, and income
  linked to a source no longer lowers the category it was given. The forecast reads budgets, so its everyday-spending line can change
  slightly for a month with such a row.
- No existing assertion was changed or removed. The six-argument `BudgetService` constructor stays (it builds its `SpendingService`);
  the injected one has a seventh argument.

## One calculation of "spent per category per month"

`SpendingService` (package `categories`) is the only place that sums spending per category. It counts booked rows of private-scope
accounts (archived ones and the account of the private-expenses source included) that are not transfers and that the source still
reports, booked within the month. A split row counts each part with the part's signed amount; any other row counts in the owner's choice,
else the rule's, else in "no category" (the key `null`). Spent is minus the sum. One streamed query reads a range of months (the review
month and the twelve before) and adds with `Math.addExact`. Rows that are income are left out and handed back as `LeftOut`, so the page
can list them.

### Assumption: "other income" is left out of spending too

The spec names `IncomeService.countedForASource` as the set to leave out, which covers rows counted for a source. Rule 1 also says an
uncategorised, unlinked incoming row is "other income", and the review's savings are income minus spending: if that row stayed in the "No
category" spending it would count twice (income up, spending down). So `SpendingService` leaves out `IncomeService.countedAsIncome`, which
is `countedForASource` plus other income (the rows `month` puts in `other`), both from one query and one `IncomeAttribution` call.
`countedForASource` is kept as specified. The effect is only on the "No category" line, where such rows are listed as "counted as income,
not as spending", the same as linked income without a category.

## Income counts for the month it was meant for

`IncomeService.month(M)` is unchanged in that. The review lists two kinds of rows, each linking to its transaction: payments booked in
another month that count for M (rows of `month(M)` whose booking month is not M), and payments booked in M that count for M-1 or M+1
(rows of `month(M-1)` and `month(M+1)` booked in M). With these lists, the incoming transactions of the month add up to the review's
income minus what was booked elsewhere plus what counts elsewhere plus the refunds counted in categories (`MonthlyReviewServiceTest`).

## Average

History starts at the month of the earliest `TransactionService.firstBooked()` among the private accounts (bookkeeping included). n is
the number of months among M-12 to M-1 not before that month (0 to 12). Average = sum over those n months / n, rounded half away from zero
(`MonthlyReview.average`); a month without spending in the category counts as 0. The page always says n. With n = 0 there is no average,
no difference and no biggest changes. Difference = spent - average. The "No category" line gets an average and a difference too; it is
never a biggest change.

## Biggest changes, savings rate

Categories only, n >= 1, difference not 0, at most five, by absolute difference then name (decided in `MonthlyReview`). Savings = all
income of the month - total spending; the share is savings * 100 / income truncated toward zero, shown only when income is above 0.

## Incomplete month (hard rule 9)

`MonthlyReview` decides; the view shows. Accounts looked at: those of `BudgetService.basis()` that have at least one transaction. Each
reason names its account: (a) stale per `BudgetViews.staleOf` (the page passes that map to the service), (b) the latest delivery is before
the start of the day after the month's last day in the application's zone (an account that never had a delivery counts here too),
(c) the earliest booked row is after the first day of the month. Assumption: an account with transactions but no booked, non-transfer
row (only pending rows or transfers) has no first booked date, so (c) does not apply to it. The block stands above the totals and the
totals are marked "incomplete". The usual age line is always shown.

## The page

`/monthly-review` (the review inbox keeps `/review`). Default: the last full month; `?month=YYYY-MM` for an earlier one; the current month
or later gives one line, a link to the last full month and status 200; an unreadable month gives its error and status 400. No script, no
chart, no setting, no migration; a GET writes nothing and logs nothing. Each category line links to `/transactions` with `scope=private`,
the month's first and last day and `category=<id>` (`none` for no category), so each figure can be traced there. When rule 1 left income
out of a line, the line says how much and lists those rows; the line's figure is then minus (incoming plus outgoing of that page) plus that
amount.

## Left out (own issues)

Fixed costs and reservations sections (#242, #243), linking categorised incoming money to a source (#244), bars per category (#245), the
yearly review (#121).
