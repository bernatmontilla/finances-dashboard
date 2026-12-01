# 124: the amount put in and the gain or loss of an investment account

First slice of #124 (plan #129, M5). Left out on purpose and filed apart: deposits and withdrawals taken from transactions (#279),
values from a CSV file (#280), the total gain or loss on the wealth page (#281, needs #265).

## The value stays a balance

The value of an investment account is its newest balance, typed, corrected and removed through the existing balance forms (decision 7).
Nothing about how balances are stored changed. The new thing is only what was put in.

## Deposits and withdrawals: `investment_flow`

Migration `V27__investment_flows.sql` adds a table (a new table only; no existing row changes). `amount_cents` is signed: positive is a
deposit, negative a withdrawal, never zero; `flow_date` is a plain date; `entered_at` is UTC. `InvestmentService` is the only writer. No
sync, import, restore or migration writes it (hard rule 10); the backup is the whole database file, so the table is in it without a
format change, and an older backup (database version 26) restores with an empty table (`BackupServiceTest`).

The owner types an amount **without a sign** and chooses deposit or withdrawal; a typed sign, zero, a date in the future, an unknown
direction are refused with a reason (message key `error.investment.*`). Flows are taken for an account of kind `investment` of any
source (the amount put in is the owner's own record, whatever feeds the value), never the bookkeeping account and not while archived.
A change of kind away from `investment` is refused while the account has flows (`KIND_CHANGE_HAS_PUT_IN`, the same idea as
`KIND_CHANGE_HAS_BALANCES`): otherwise the entries would silently stop counting. A total that does not fit a `long` is refused, never
wrapped. Correcting and removing are on a page of their own (`/accounts/{id}/flows/{flow}/edit`); a flow of another account is a 404.

## The gain is measured at the day of the value

gain = newest value − what was put in up to and including the day of that value (`finances.money.InvestmentResult`, pure, `long` only).
Comparing with today's total would show every deposit made since the last valuation as a loss. What was put in after the value is
shown apart ("since ...") and counts once a newer value is entered.

The return is simple and in integers: tenths of a percent = `gain * 1000 / put in`, truncated toward zero, shown with one decimal and
labelled "not per year". It is not shown when the amount put in is zero or less, and anything that would overflow a `long` is left out
(the gain in euros stays when it can be worked out). Same precedent as `BudgetProgress` and `MonthlyReview` (hard rule 8).

A value with **no deposit or withdrawal dated on or before its day** (every investment account right after this change, or one whose
only deposit is later than the value) shows no gain and no return, only "no gain or loss yet": the whole value would otherwise look like
a gain. A real sum of zero or less is different: the gain in euros shows, the return does not. A sum or gain of `Long.MIN_VALUE`, which
`Money` cannot hold, is refused when entered (`TOTAL_TOO_LARGE`) and left out when computed.

## Age (hard rule 9)

The gain and the return carry the date of the value, and the `stale` fragment is shown whenever `FreshnessService.standing` marks the
value stale (100 days for investments by default). With no value the page says there is no gain until a value is entered and shows no
zero. The amount put in is the owner's own record and never goes stale.

## The chart

`PutInSeries` (pure) is a step line from the first flow to today with no gaps. `LineChart.of(segments, putIn, owed)` draws it as a
second path on the same scale (dashed by CSS class `put-in`, so it can be told apart without colour; no style attribute); the days
run from the earliest start to the latest end of both lines and the highest and lowest figure cover both. `LineChart.of(segments, owed)`
is unchanged. With fewer than two values the existing "needs balances from two different days" text stays and the put-in line alone is
not drawn.

## Export

`investment_flows.csv` is the new last entry of the data export zip and has its section in `docs/contracts/data-export-csv.md`
(additive; columns `id, account_id, account, flow_date, direction, amount, amount_cents, currency, entered_at`). The three tests that
list the zip's entries (`DataExportTest`, `SettingsBackupPagesTest`) now list it: the spec changes that behaviour.

## Demo data

The demo investment account ("Investments (Sample Savings Bank)", unchanged name) gets a deposit of 100.00 every month for two years,
one withdrawal of 300.00 and a value every quarter, a gain that grows and then a loss at the newest value. The values are set as a share of
what was put in up to their day, so the picture is consistent.
