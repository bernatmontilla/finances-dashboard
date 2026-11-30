# 122: forecast of the private balance and its lowest point

## What was decided

- **Nothing is stored and nothing is migrated.** The forecast is worked out when the page or the overview is read; a GET writes no row, so a sync, an import,
  a restore and a migration have nothing to lose (hard rule 10), and `BuildUp`, `HeadlineService` and every stored figure are as they were. A test counts the
  rows of every table before and after loading both pages.
- **The rules are `finances.money.Forecast`** (pure: no clock, no database, no logging): start date, start balance, dated events, period ends in, periods and
  lowest point out. The balance is worked out for **every day**, with all events of a day applied together (the balance is the end of the day; the order of
  events inside a day is not known). The lowest point is the minimum over every day from today, the start balance included, and a tie goes to the earliest day.
  Sums use `Math.*Exact`; an overflow is `Status.TOO_LARGE`, never a wrapped figure and never a 500. `Forecast.spreadDaily` splits an amount over days as
  `floor(A*(i+1)/n) - floor(A*i/n)`, so the parts add up to the amount exactly.
- **`ForecastService` (package `sync`, next to `HeadlineService`) only collects facts**, always from the source that the page showing them already uses:
  - *Start balance*: the sum of the counted lines of *Private free to spend* (`HeadlineService`), not its total (the reservations are not paid yet, so they do
    not lower the balance). When that number is hidden (no private current account, an account without a balance, too large) the forecast is hidden with the
    same reason: unknown is never zero.
  - *Fixed costs*: the new `FixedCostService.chargesToCome(scope, from, to)`, which reads each month with the same status rules as `months(scope)` (a tick or a
    match that was not unticked means paid, a skip means skipped, paused and ended have no charge) and goes through `ChargeSchedule`: no second schedule
    calculation. A charge of this month that is overdue and not paid counts today, flagged *late*. A fixed cost tied to an account that is not counted
    (savings, investment, debt, archived) is left out; one without an account counts.
  - *Income*: `IncomeService.month(m)` for this month and the next three, `max(0, expected - received)` per source; a repeating source on its
    `chargeIn(m)` date, an irregular one on the last day of the month, a date that has passed counts today, income that no source claims counts for nothing.
  - *Reservations*: each open private reservation leaves in full on `max(dueDate, today)` when that is within the horizon. This is a forecast of **balances**:
    no money moves for a reservation until it is paid, so it is not spread over months (that is the *free to spend* build-up).
  - *Everyday spending*: for each budget of this month, what is left (`max(0, limit - spent)`) spread over today to the end of the month, and the limit that
    applies this month spread over every later month (a limit cannot be set ahead, `119-budgets.md`). Spending in a category without a budget is not
    included (left out, see below).
- **Points**: today+7, today+14, ... while before the end of this month, then the end of this month (a single point, today, when today is the last day), then
  the end of each of the next three months. Weekly points run from today, not by calendar week.
- **Age and stale (hard rule 9)**: no new rule. The age is the oldest of the start accounts' balances (`HeadlineViews.privateHeadline`, which also lists every stale
  account with its reason) and of the transactions the spending and dates rest on (`BudgetService.basis()` through `IncomeViews.basis`, the same fragment as
  the budgets page). A stale forecast still warns on the overview, marked stale.
- **Overview**: a notice `#forecast-warning` outside `#headlines`, in the style of the budget notice, only when the lowest point is below zero or strictly below
  the threshold, and never when the forecast is hidden. Each period of the page is a `<details>` (no script); the period that holds the lowest point is open and
  the lowest-point line links to it. Everyday spending of one category is one line per period, the rest one line each; the lines add up to the end balance.
- **Property `finances.forecast.warn-below-euros`**: whole euros from 0 to 1,000,000, default 0 (below zero always warns). Read as a `String` and parsed in the
  constructor so that every wrong value (`-1`, `1000001`, `abc`, an empty one) fails the start with a message that names the property; a `long` parameter would
  have turned `abc` into a conversion error that does not.
- **Nothing is logged**: no name, amount or IBAN (hard rule 11); a log-reading test loads both pages.

## Assumptions (from the spec)

- Irregular income without a date arrives on the last day of its month (never lifts the lowest point too early). Late income and overdue fixed costs both count
  today. A budget amount that includes a private expense paid from a business account still lowers the forecast (only more cautious). The threshold is a
  property, not a settings page.
- A fixed cost may also be inside a budget, so it can be counted twice; the page says so.

## Differences and things that follow

- Nothing differs from the spec. One thing the spec left open: `Forecast.Event` carries a `late` flag so the page can say "expected, not yet happened: counted
  today" for income, fixed costs and reservations whose date has passed.
- Left out, filed as issues: spending in categories without a budget from their average (#207), removing double counting between a budget and a fixed cost
  (#208, after #194), a forecast of *Private free to spend* (#209), the threshold on the settings page (#210), a chart (#211).
- The local build took a little over three minutes on this machine (JDK 25 from apt); the new tests add a few seconds.
