# 123: balance history and the account chart

First slice of M5 (plan #129): every account page draws its balance over time. The wealth page (net worth) is #265; it reuses what is
built here. A balance per imported CSV row is #266, a shorter balance list for long daily histories is #267.

## One value per day

`AccountService.dailyHistory` gives, for each `balance_date`, the row that `history()` lists first (the highest id; typed, imported and
bank rows alike), oldest day first. It is the rule of "latest balance" (decision 7) applied to every day. Archived accounts keep their days.

## Gaps are gaps, never zero

`finances.money.BalanceSeries` (pure) carries each day's value forward until the next one, or for `limitDays` days when the next one is
further away; the line then breaks and nothing is drawn until the next value. The last value is carried to today, or for `limitDays`
days. `limitDays` is `FreshnessService.limitDays(account)`, the same per-kind days that make a figure stale (`Freshness.byHand`, "older
than": exactly the limit is still one line, one day more breaks it), so the chart and the stale mark never disagree. The page says that a
break is not zero (`chart.gapNote`).

## Drawing

`finances.web.LineChart` turns segments into SVG path data and caption figures; it knows no accounts, so the wealth page and the
after-tax history (#42) use `fragments :: lineChart(chart)` unchanged. A step line (a balance stays what it was until the next one is
known), x = day index, y from 0 (highest) to 100 (lowest) computed in `long` only; equal values sit at 50; a zero line is drawn only
when the values cross zero. A range that does not fit a `long` is refused (no chart), and the multiplication falls back to a coarser
integer scale instead of wrapping. The figures are text (`figcaption`), the picture is `aria-hidden`; no style attribute, no script, no
other host (decision 121). A debt chart draws the amount owed, stored positive (decision 7), in the colour of debts.

## What is kept

One balance per account per day is kept for good (about 365 small rows per account per year). A bank may be fetched several times a day
(each fetch stores a row); `AccountService.thinBankBalances` deletes, for days before the last seven (`BankSyncService.FULL_DETAIL_DAYS`),
all but the last bank row of a day, at the end of `syncAll` while the lock is held (not when the run is busy or the client is not
configured). Only rows a bank reported (`as_of_basis is not null`) of an account a bank feeds now can go; what the owner typed, corrected (a correction clears the bank basis) or a CSV import stored never does (hard
rule 10). A failure in the thinning is logged as a fixed line and never fails the sync. Migration 26 (`balance_thinning_floor`, one row) records the highest balance id at the time; a row with an id up to it is never thinned: before this change a
correction by the owner kept the bank columns, so a corrected row of an older release cannot be told from a bank row. Old rows are therefore kept as they are (the
owner may thin them by hand); a correction from now on clears the bank columns, so every row after the floor is safe to judge by them. The table changes no balance.

## Tests changed

- `AccountsPagesTest.theOwnerAddsAccountsEntersBalancesCorrectsOneAndSeesThemOnTheOverview`: its order check looked at the first
  occurrence of each amount on the page. The chart above the list now names the lowest and the highest amount (the spec), so the check
  looks at the page after the chart: the same order check on the same list.
- `DemoDataTest.everyNameAndIbanIsOneOfTheFictionalTable`: the new demo investment account has no IBAN (the spec), so the query skips
  accounts without one; every IBAN that exists is still checked.

## Demo data

A new manual investment account and two years of balances for every account. The current and the business account have one every ten
days (a monthly balance is further apart than their 14-day limit and would only show dots), the others one every thirty days; the
savings account has none for four months, so the page shows a break in the line.
