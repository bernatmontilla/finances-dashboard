# 287: link debt payments to transactions

Follow-up of #125 (debt terms), #289 (debt figures on the wealth page). The owner answered the open questions on the issue; this is what
was built from the spec and those answers.

## What the owner sees

On a debt account's page: a **Lender** (the IBAN or name the payments go to; without one, the debt account's own IBAN), a list of
**Suggested payments** (booked spending to the lender that is close to the monthly payment) with *Confirm* and *Not this debt*, and the
confirmed ones folded under *Linked payments*. Nothing counts until it is confirmed (owner's answer 1; the same rule as the investment
flows of #279).

Under the lender's balance ("Owes ... from the balance of D") a second line, **calculated for today**: the newest lender balance run
forward with the linked payments. It is dated by the newest linked payment and carries the stale mark of the lender's balance, and only
that (a `Line.of` line). Net worth, the balance chart, `NetWorthService.today()` and the wealth totals still use the entered balances
(answer 3; switching them is #558). The line is absent while no payment is linked after the newest balance, and then says so.

## The rule in `DebtSchedule`

Pure, `long` cents, `Math.*Exact`. A step is the same as in #125; only what is taken differs:

- a month in which a payment is linked takes the **sum of the links booked in it after the date the calculation starts from**, capped at
  what is owed (so a payment booked on or before a lender balance is in that balance and is not counted again);
- any other month takes the payment of the terms in force (answer 2).

So there is one rule, and months **before** the first linked month are worked out exactly as before. The first linked month only decides
which unlinked months are *named* ("assumed from the terms, no payment linked", `assumedMonths`; a pause month counts and takes 0). A month
whose links all come before a mid-month lender balance takes 0 more and is not assumed: the balance has them already.

`interestInYear`, `difference` and `steps` take the same list of `Paid(day, cents)`, so the account page and the wealth page (#289,
answer 4) cannot disagree; the old signatures pass an empty list, so every existing assertion is unchanged. `project` is unchanged: the
payoff and the interest still to pay run from the newest lender balance on the terms (#559). `balanceToday` takes the links booked after
both the newest balance and the last month-end off the last step's balance (the interest of the month in progress is not added yet) and
never goes below 0.

### The hand calculation (also in `DebtScheduleTest`, `DebtViewsTest`)

10,000.00 owed on 2026-01-31, 6.000% a year, 200.00 a month from 2026-01-01, today 2026-05-04; linked: 210.00 booked 2026-03-02 and
190.00 booked 2026-05-03. Interest is `(balance * rate + 600000) / 1200000`.

| Month-end | Interest | Taken | Why | Owed after |
|---|---|---|---|---|
| 2026-02-28 | 50.00 | 200.00 | before the first linked month: the terms | 9,850.00 |
| 2026-03-31 | 49.25 | 210.00 | linked | 9,689.25 |
| 2026-04-30 | 48.45 | 200.00 | no link: assumed, named "2026-04" | 9,537.70 |

Balance for today: 9,537.70 - 190.00 = **9,347.70**, dated 2026-05-03. Interest in 2026: **147.70** (147.75 without links). With a lender
balance of 9,700.00 on 2026-03-15 added: the difference is -150.00; March takes 0.00 (the 03-02 link is in the balance), April assumes
200.00; today 9,407.24, interest 147.24.

## Suggestions: worked out when the page is read

`DebtService.proposals` reads and writes nothing (a GET stores nothing, and no sync, import or restore code changed). A row is suggested
when it is booked spending on an account of the debt's scope (archived included; not the bookkeeping account, not the debt account
itself), booked after the oldest balance entered, to the lender (`FixedCostService.isCounterparty`: the IBAN when there is one, else the
name), within a tenth of the monthly payment in force on its booking day (`ReservationService.amountGap`/`amountClose`; no terms or a
pause: none), not linked to any debt, not dismissed for this one, and, once a payment is confirmed, within
`FixedCostService.MATCH_DAYS` of a whole number of months from the newest confirmed one (terms carry no due day, so the only "expected
date" is that of a confirmed payment). Confirming and dismissing check the rule again: a row that no longer fits is `PROPOSAL_GONE` (400);
a transaction that does not exist, or a link of another debt, is 404. The page shows the newest 12 and counts the rest.

## Storage and names

V43 (new tables only; main ends at V42 (Fixed cost proposal exclusion), so this is the next number and leaves no gap, which Flyway would refuse on an installed database once a lower number landed later. This PR first claimed V41 and was renumbered to V43 at its rebase after main took V41 and V42): `debt_lender`, `debt_link` (one transaction, one link: the primary key), `debt_link_rejection`. All
reference `debt`, so a debt that has a lender or a link cannot change kind away from debt (`AccountService` already refuses that while
terms exist). Only `DebtService`, from the owner's forms, writes them (hard rule 10); changing or removing the lender never removes a link
or a dismissal. `GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope` refuses the word in Java strings, so tables, columns, routes and the
message keys used in Java say *lender*, *link*, *calculated* and *assumed* (the text a user reads may say "payment").

## Export (hard rule 4)

`debt_lenders.csv`, `debt_links.csv` and `debt_link_rejections.csv` are added at the end of the data export zip (entries 36 to 38) and in
`docs/contracts/data-export-csv.md`: additive, the contract stays at version 1 and the first 35 entries are unchanged. The tests that
named the *last* files of the zip moved with them (the spec changes that). A backup made at database version 38 restores and migrates to
the new tables, empty.

A link counts only while its transaction is still spending (a negative amount): if a linked row is later corrected to zero or positive, the link stays stored
but is left out of the list and the calculation, so it can never raise the balance (`DebtService.links`).

## Not done (filed as issues)

Net worth, the chart and the wealth totals on the calculated balance (#558); payoff and interest still to pay from the calculated balance
(#559); undo a dismissal (#560); the link on the transaction page and in the transactions CSV (#561); linking without a confirm (#562);
naming assumed months on the wealth page (#563).
