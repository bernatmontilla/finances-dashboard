# Eight bugs from the code review of 23 December 2026

The owner asked for a review of the whole code and then for these fixes, in one pull request with one commit per area. There is no issue
for them; each was first reproduced by a test with fictional data.

## 1. A reference the bank repeats no longer overwrites a payment

`TransactionService.storeOne` treated `entry_reference` as unique, while `6-enable-banking.md` says some banks repeat it. A second payment
under a known reference replaced the first, and its note with it. For source *bank* only:

- **A batch that gives one reference to transactions that differ** (`repeatedReferences`): each is told apart by its fingerprint (date,
  amount, counterparty, description).
- **Otherwise** a booked row is the same transaction, corrected, when it has the same day and the same amount or counterparty, or the same
  amount and counterparty at most 7 days apart and on a day this fetch asked for (one that was not asked for is not missing). Anything else is
  another payment.
- The second payment is stored **without its reference** (the unique index stays, so no migration) and is found again by its fingerprint.
  The reference stays readable in `raw`, and that is looked at before the row that holds the reference (`sharingReference`): the second of two
  equal payments stays itself, also when it is corrected, when the bank no longer lists the first. It can still take over its own pending row, with the owner's note.

After the review in CI (one round): a row kept without its reference is also found when **nobody holds the reference any more** (the holder
was removed as no longer reported, or was booked under another reference), by the same fingerprint: the same payment delivered again is not stored
twice. When the row a booked delivery takes over is the holder itself, it keeps the reference whatever the order of the batch. A kept row that the
bank corrects (a new fingerprint) takes the next free place under it, so it cannot meet a row of another source in `transactions_by_fingerprint`.

CSV imports already refuse a repeated reference, and the bookkeeping source's reference is its own id: both are unchanged.

Limits: two payments equal in all four fields *and* the reference count as one (it cannot be told from one listed twice). While a reference
is held by a booked payment, a new or changed pending one under it shows only once it is booked. What an earlier sync overwrote does not come back. A
correction that changes too much at once counts as another payment, and the old row stays next to it: the date with the amount or the
counterparty of a booked one, the date of one from before the period that was fetched, the amount with the counterparty of a pending one, or anything of one whose reference repeats in the batch. A row
too many can be seen on the page; a row overwritten could not.

## 2. A stalled answer no longer holds the sync

`HttpRequest.timeout` stops at the headers. `EnableBankingClient.exchange` now limits the whole exchange to twice
`finances.outbound.timeout-seconds` (the headers keep the old limit, the body gets as long again, so a long first history still fits) and
closes the connection. A body is at most 32 MB (`BodyHandlers.limiting`, JDK 25).

## 3. Payments before a fixed cost's first charge date are not averaged

The forecast averaged them as everyday spending next to the fixed cost's own charges. `FixedCostService.arrivedPayments` now also runs the
rhythm backwards (`ChargeSchedule.beforeFirstIn`) and leaves out a payment that would have matched: the window and the tenth of
`matchPayments`. Nothing is linked or stored, and the history and flags still begin at the first charge. A payment further off in date or
price stays in the average, so the forecast is then too low rather than too high.

## 4. A CSV file that ends inside quotes is refused

`CsvParser.wholeFile` throws `UNCLOSED_QUOTE` with the row where the quote was opened; nothing is stored. Samples (the detector, the first
rows of a preview) may be cut off inside quotes and stay lenient.

## 5. A charge at the end of a month stays to come in the next one

`FixedCostService.carriedOver`: last month's charge that is not paid counts as still to come, and as overdue, until its 7-day window closes;
then the missing flag is about it, as before. It is in the summary (Today, the fixed costs page), the forecast and what a budget counts as
committed, because it will be booked in this month. Only for a fixed cost with a counterparty: another one is ticked by hand in its own
month. The fixed cost's page has a card for that charge with "Mark July as paid" and "Skip July" (the existing `mark-paid` and `skip`, which now
accept this month too), because the other buttons there are about the new month. "x of y paid" on the page still counts this month's charges only.

## 6. One unlinked payment pays one fixed cost

This replaces the known limit in `384-arrived-charge-counts-as-paid.md`. `FixedCostService.settling` is the one rule: the newest charge in
the window, at any amount, unless another fixed cost of the same counterparty waits for one of the same charges. Then they are divided,
closest amount first, then closest date, as in `matchPayments`. Fixed costs that are linked through
each other's charges are divided together, so each comes to the same answer. The status, the history, both flags and the forecast use it, so the one that got
nothing stays to come and is reported missing later. Extra reads happen only when two fixed costs can share a counterparty.

## 7. A bill paid from a reservation is not averaged

`ForecastService.averageEvents` also leaves out `ReservationService.linkedPayments()`. The next round of a yearly bill is an open
reservation, so it already leaves as an event of its own; a one-off that was reserved for is not everyday spending.

## 8. A payment to the business marked "Not a transfer" counts once

`296-business-paid-income.md` let the IBAN decide that the payment lowers the income, also when the owner said it is not a transfer; it was then
spending as well. `IncomeService.paidByTheBusiness` now reads transfers only (`is_transfer = 1`), so a marked one is spending and the income
stays. No test held the old rule. This was proposed to the owner and can be turned around in that one condition.

## The date of an ending consent on Today

With the forecast corrected, the demo has no forecast warning any more and shows this card instead, with its date as `2027-01-02`. It is written in
words now, as #736 and #826 ask of every page. `StalePagesTest` held the old form; it is the one assertion changed.

## Compatibility

No migration, no new dependency, no change to a contract, the backup or the configuration names.
