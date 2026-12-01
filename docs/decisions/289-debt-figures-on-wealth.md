# 289: debt figures on the wealth page

Follow-up of #125 (debt terms), after #265 (wealth page). The wealth page gets a section `wealth-debts` right before the investments
section: **interest this year** added up over the debt accounts, and **debt-free in**, the latest payoff month. Last year's interest and
one block per debt (both years and the payoff, with the reason where a figure is missing) are under *Details per debt*. The interest still to pay and a projection of net worth are left out (#338, #339).

## The rules stay where they were

`DebtSchedule` is not changed. `NetWorthService.debtItem` calls `interestInYear` (this year and last year) and `project` with the same
inputs as the account page (`DebtViews.figures`: every daily balance, the terms oldest first), so the two pages cannot disagree.
`dailyHistory` is read once per account and reused for the chart. `finances.money.DebtTotal` (new, pure, `long` cents, `Math.addExact`)
only adds and names; `WealthViews` only formats.

## Partial, never silently

As for the investments (#281): a debt counts in a year's total only when its own `interestInYear` has a figure that fits. A debt without a
balance, without terms, with no month of the year that has both, or too large is left out and named in the details with its reason; the
section says "over N of M debt accounts". No debt counted: "no figure", never 0. A counted debt whose year starts after January (its
`YearInterest.from()`) says from which month, and the total says some of it is of fewer months. A sum that overflows is "too large".

## Debt-free in

A month is shown only when every debt account has an end (`PAID_OFF`, or `ALREADY_PAID`); it is the latest payoff month. All debts
`ALREADY_PAID`: "nothing owed". Otherwise no date, and each debt without one is named with its reason (no balance, no terms, the monthly
amount does not cover the interest, paused with no end entered, not within 35 years, too large).

## Age and stale

The age is the oldest newest balance of the debt accounts that have a balance, and the stale mark lists the stale ones, with reasons
(hard rule 9). Terms never go stale (#125). The section says the figures are calculated from the balances and terms entered, not read
from payments (#287 is not built).

## Which debts

The `Kind.DEBT` lines the wealth page already counts: active, both scopes, never archived, never the bookkeeping account. No debt
account, no section. The key names say "monthly amount" and "payoff", never "payment" in Java (`GuardTest`). No migration, no contract
touched, a GET stores and logs nothing.
