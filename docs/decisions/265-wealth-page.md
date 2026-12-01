# 265: the wealth page, net worth today and over time

Slice of M5 (plan #129), on top of #123 (`BalanceSeries`, `LineChart`, `fragments :: lineChart`). Left out on purpose: the amount put in and
gain or loss (#281), goals (#285), debt figures (#289), a runway line (#293), forecasts of net worth. Filed apart: counting archived accounts in
past net worth (#328, needs an archive date).

## What it is

`/wealth` (navigation entry after *Yearly review*) shows net worth today, over time, the parts per kind and per scope, and every counted
account. Nothing is stored: a GET reads, asks nobody for anything and logs nothing (hard rules 10 and 11). `finances.money.NetWorth` holds the
rules (pure, `long` cents, `Math.*Exact`, no clock, no database); `NetWorthService` chooses the facts; `WealthViews` formats.
`NetWorthTest` tests the rules without the web layer.

## Which accounts count

Every active account (`accounts.list(false)`) of both scopes and all four kinds. Archived accounts and the bookkeeping account never count.
Like runway (decision 127), the app records no archive date, so a past day cannot know which accounts it had: the history is of the accounts
in use now. The business current account counts at its gross balance; the page shows one line under it saying that the part that can be spent
is *Business available* (after estimated taxes), linking to `/build-up/business`. The page does no tax calculation.

## Sign

Net worth = current + savings + investment - debt. A debt balance is stored as the positive amount owed (decision 7) and is subtracted as
stored; the debt part of the page is shown as an amount owed (`balance.owed`). A scope's part is its own assets minus its own debts. A debt
above the assets gives a negative net worth, shown with its sign.

## Today

The sum of each counted account's newest balance, stale or not, as runway and the account page do. Its age is the oldest of those balance
dates, and it is stale when any counted account is stale (`FreshnessService.standing`); the stale mark names each such account with its reason.
A counted account without a balance means no figure; the page names it, and only the kind and scope parts that contain it have no figure.
A sum that does not fit in a `long` is "too large", never a wrapped number.

## Over time

For each counted account the daily balances are carried as the account chart carries them (`BalanceSeries.of`, `FreshnessService.limitDays`).
A day is complete only when every counted account has a value that day; otherwise the day is a break in the line, never zero (this includes the
days before an account's first balance and after its limit runs out). A day whose sum does not fit in a `long` is a break too. The work is one
pass over the days, each account walked with a cursor over its steps, so years of daily rows stay cheap. Fewer than two complete days: no chart,
one line saying there is not enough history yet. `BalanceSeries.valueOn` moved there from `RunwayService`, unchanged (runway tests pass as they
were).

A stale account makes the chart end before today while the figure for today is still shown with its stale mark: the same as the account page.

## Tests changed

None changed or deleted. The demo test gained one assertion on `/wealth`; the demo data already gives every account two years of balances.

## Found in review

- When the line stops before today (a stale account ends the chart early), the page now says on which day it stops and why, so the reader does
  not wonder why the line does not reach the figure above it.
- The chart caption can break a line between a minus sign and its amount at 360 px. `LineChart` and its fragment are shared and the spec says to use
  them unchanged, so this is not fixed here; it belongs to a change of `LineChart`.
- A running total that overflows only in between (not at the end) shows as "too large": honest, no wrong number, and needs amounts no
  installation has. Not changed.
