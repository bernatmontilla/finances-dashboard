# 127: runway of the private savings

First slice of #127 (plan #129, M5). Left out on purpose and filed apart: business runway (#292, needs an owner decision on which rows
count as "from the business"), the runway line on the wealth page (#293, needs #265) and a chart of the history (#294).

## What it is

Runway is how many months the private savings would cover the average monthly spending. Two figures: **savings** (active private accounts of kind
savings) and **savings and investments** (the active private investment accounts added; their balance is their value, decision 124). It is an
estimate, shown rounded **down** to one decimal ("8.1 months (estimate)"), so it never promises more than the savings cover. It never feeds a
headline number and nothing is stored: everything is worked out when the page is read, and a GET writes nothing and logs nothing (hard rules 10, 11).

`finances.money.Runway` holds the rules (pure, `long` cents, `Math.*Exact`, no clock, no database); `RunwayService` only chooses which facts
count; `RunwayViews` formats. A calculation on a page has a unit test without the web layer (`RunwayTest`).

## Which facts count

- **Savings**: the newest balance of each active, private account of kind savings. Archived accounts, business accounts, current and debt
  accounts and the bookkeeping account are never counted.
- **Spending** is `SpendingService.spending(from, to)` and nothing else, the one calculation the budgets and the reviews read, so runway
  never disagrees with them: transfers excluded, private expenses of the bookkeeping source included, income of a source excluded, a refund
  lowers its month, fixed costs included (they are transactions). A month's figure is the sum over every category plus "no category".
- **Average**: over the full months before the current one, at most twelve and never over a month before the first booked row of any private
  account (`MonthlyReview.averageMonths`, `MonthlyReviewService.historyStart`). The current month is incomplete and never counted. A month
  without spending counts as zero. The page always says over how many months the average is taken.
- **Figure**: `floor(savings x 10 / average)` tenths. Savings of zero or below give 0.0. No months of history, an average of zero or below, and an
  amount that does not fit in `long` cents each give no figure and a reason (`NO_HISTORY`, `NO_SPENDING`, `TOO_LARGE`), never a wrapped number
  and never a 500.
- **Unknown is never zero**: a counted account without a balance hides that figure and is named. An investment account without a value hides only
  the second figure.

## Goals and reservations (the decision the issue left open)

- **Savings goals count as available.** A goal is a label on money that is still in the account, and the owner can stop saving for it. The page
  shows "of which X is assigned to goals" (the sum of `SavingsGoalService.ofAccount(...).assigned()` of the counted savings accounts; the
  investment accounts' share is a second line) and the figure does not change.
- **Reservations are not subtracted.** They already lower *Private free to spend*, which is built from current accounts, and runway counts no
  current account, so subtracting them again would count them twice. The page says this in one sentence.

## Age and stale (hard rule 9), no new rule

A figure is stale when a counted account is stale (`FreshnessService.standing`), or when an account of the spending basis is stale
(`BudgetService.basis()` with `BudgetViews.staleOf`, as on the forecast and the budgets page). The page lists each stale account with its reason;
the age shown is the oldest counted balance, and the spending basis's oldest delivery comes with the `budgetBasis` fragment. The overview line
carries the same stale mark and the same age fragment (`fragments :: runwayAge`).

## When the average may be too low (found in review)

History starts at the first booked row of any private account, and a month without rows counts as no spending. If another account of the
spending basis only began later, whole months it was not connected for would count as zero and runway would read too high with no mark. The page
and the overview line therefore list, with the account, the reasons of `MonthlyReview.gaps` that apply to the averaged months: an account whose
first transaction is after the first averaged month (the first month itself may be partial, because history starts on the day of the first row),
and one whose latest delivery is before the end of the last averaged month. Stale accounts are listed with their own reasons already. Nothing is
hidden: the figure stays, with the warning that it may be too high.

## How it moved

A list of the last twelve month-ends (a table would scroll sideways at 360 px; the chart is #294). Savings at the end of a month: each
savings account in use now, carried as `BalanceSeries` carries it on the chart (a balance counts for as long as it would count as fresh). A day
without a value for any account makes the row "not known", never zero. The average of a row is over the full months up to and including that
month, at most twelve. Only accounts that are active now count; re-deciding the set of accounts of a past month would need data the app does
not keep. The history does not show the investments variant. The overview line does not need it, so `estimate(false)` leaves it out and the overview does not run those queries.

## The overview

One line outside `#headlines` (`id="runway-line"`), only when an active private savings account exists. It links to `/runway` and carries the
same age and stale mark. There is no navigation entry (so the nav fragment only gains the `runwayAge` block next to it in `fragments.html`): the page is reached from the overview and, later, from the wealth page (#293).

## Left out

No migration, no property, no new dependency, no change to `SpendingService`, `HeadlineService`, `BuildUp` or `Forecast`.
