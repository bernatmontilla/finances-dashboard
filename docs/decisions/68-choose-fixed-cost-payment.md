# 68: Choose the matched transaction of a fixed cost by hand

Left out of #63. Matching (`63-fixed-costs-matched.md`) pairs a booked payment with an occurrence by counterparty, a tenth of the amount and
7 days. A payment those rules miss, or a wrong match, could not be fixed except by ticking the month, which shows no transaction.

## What the owner can do

On the fixed costs page the menu of a running fixed cost with a charge this month has **Choose the payment**: `GET /fixed-costs/{id}/payment`
lists booked spending of the cost's scope (archived accounts included, `TransactionService.bookedSpending`, the same list as the reservation
picker of #51), from 60 days before the earlier of today and the expected date, up to today, at most 100. `FixedCostService.paymentChoices`
decides the order: the one linked now (marked *Linked now*), then the likely ones (the counterparty's at any amount, or an amount within a
tenth and a date within 14 days of the expected date: closest amount, closest date, lowest id), then the rest newest first. A transaction that
already marks another fixed cost's month is listed, disabled and marked, so the owner sees why it is not offered. `POST` with `transaction`
links it; choosing another changes the link; the old transaction is free again.

## Storage (migration V41)

`fixed_cost_match.chosen_by_hand` (0 or 1, default 0). A chosen link is the owner's word (hard rule 10):

- `matchPayments` never moves a link anyway; it still does not touch a month that has one.
- `update` drops the links of this month and later, and of earlier months, that no longer fit a changed counterparty, account or scope (#184).
  It now keeps `chosen_by_hand = 1` rows: the owner picked that transaction for that month, so a changed IBAN does not undo it.
- Choosing is the owner's last word on the month: an earlier tick, untick or skip of it is deleted in the same transaction (as a tick deletes
  an untick and a skip in `tickMonth`).

A chosen link also survives a later change of the fixed cost's scope, account or counterparty: the owner's pick is not re-checked against the new
terms, so the month may keep showing a payment from an account of the old scope. That is intended (the owner's last word); changing the choice
or *Not paid after all* is the way back.

## What `choosePayment` refuses

Not running or no charge this month (`requireTickable`: `ENDED`, `PAUSED`, `NO_CHARGE_THIS_MONTH`); an unknown transaction
(`TRANSACTION_NOT_FOUND`); one that is not booked spending of the scope, a transfer, a row of the bookkeeping tool or one the source no longer
reports (`TRANSACTION_NOT_A_PAYMENT`, the same rule as `bookedSpending`); one that already marks another fixed cost's month
(`TRANSACTION_TAKEN`, also what the unique index of V11 enforces). Its amount and date are **not** checked: a payment the rules miss is the
point. A different amount shows as a price change, which the owner answers as for any linked charge.

Only this month's charge can be chosen, like the tick: the status of a fixed cost is this month's. Past months are shown in the history (#183).

## Export (data export CSV, version 1)

`fixed_cost_matches.csv` gets a last column `chosen_by_hand` (`yes`/`no`), added at the end as the contract allows (`docs/contracts/data-export-csv.md`).
`StoredFixedCostMatch` has the new field. The backup is the whole database, so an older backup restores and migrates to V41 with every link
`no`; the manifest's schema version is now 41.

## Left out

Choosing the payment of a past month or of next month (#67 ticks next month by hand). Removing a link without choosing another stays the
existing *Not paid after all*.
