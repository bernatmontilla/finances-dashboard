# 173: Close a reservation against a private expense

Part of the M7 bundle #553. Release level: minor. This replaces the sentence "A reservation cannot be closed against a private
expense" of the *Reservations and fixed costs* decision in `117-private-expenses.md`, **for reservations only**: a fixed cost still
ignores a private expense (no charge, no match, no proposal, `FixedCostService.paymentChoices` unchanged). The #117 file itself is not edited.

## What changed

- `TransactionService.bookedSpending(scope, from, to, limit, withPrivateExpenses)` and
  `bookedSpending(scope, filter, page, withPrivateExpenses)` are new. The old four- and three-argument methods delegate with `false`, so
  `FixedCostService` and every other caller behave exactly as before (the existing `BookkeepingStoreTest` assertions pass unchanged).
- `ReservationService.paymentCandidates` (so the close page, the change page of #53 and the proposals of #55) and `searchPayments` (#54)
  use the new overloads with `true`.
- `checkPayment` no longer refuses a bookkeeping row. It refuses a row the source no longer reports (`TRANSACTION_REMOVED`, message
  `error.reservation.transaction_removed`), checked after "not spending" and before the scope check. That refusal also covers a bank row
  with `no_longer_reported_at` (a pending row is already refused as not booked, so in practice only a bookkeeping row reaches it).

## Decisions

- **Which expenses are offered**: booked, amount below zero, not a transfer (an expense to an own IBAN is not offered), still reported,
  and of the reservation's scope. The bookkeeping account is scope private, so only private reservations see them; closing a business
  reservation against one is refused with the existing `TRANSACTION_OUT_OF_SCOPE`. A refund (positive) is not listed and is refused as
  `TRANSACTION_NOT_SPENDING`.
- **No separate section or label**: the expenses sit in the same list under the same *likely* rule; the picker already shows the account's
  name. No template changed.
- **`close` still does not check `is_transfer`**, as for bank rows; only the picker leaves transfers out.
- **Search (#54)** includes the expenses: the change was one clause in the shared query, covered by a test.
- **Proposals (#55)** are built on `paymentCandidates`, so a likely private expense can now be proposed on `/reservations`. That is
  intended and consistent: it is the same payment, closed through the same page.
- **An expense the tool removes later**: the row is never deleted (#117), so the link stays. The closed list, `closedAgainst`, `reviewOf`
  and the CSV export show it as before and the transaction page shows the row as removed and still lists the reservation. Reopening
  clears the link as for any payment. `usePaidForNextRound` works the same for an expense.
- **Nothing is logged**; no migration, contract or dependency changes.
- **The headline numbers do not change**: closing a reservation, with or without a payment, already frees what it reserved.

## Tests of this bundle adapted (the spec changes that behaviour)

These tests were added by the earlier parts of the same pull request (#53, #54, #55), so no assertion that is on `main` changed.

- `ReservationServiceTest.aPaymentThatCannotSettleItIsRefusedWithItsOwnReasonAndTheOldLinkStays`: the line that expected
  `TRANSACTION_OUT_OF_SCOPE` for a bookkeeping expense on a private reservation is removed; the same case is now tested as accepted in
  `theLinkCanBeChangedToAnExpenseAndBackButNotToARemovedOne`.
- `aRowThatCannotSettleItIsNeverProposed`: the bookkeeping row is removed from the rows that must never be proposed
  (`aLikelyPrivateExpenseIsProposedLikeAnyOtherPayment` asserts the opposite).
- `aSearchLeavesOutPendingIncomeTransfers...` (renamed without "Bookkeeping"): the bookkeeping row is removed from the left-out rows
  (`aSearchFindsAPrivateExpenseButNotARemovedOneOrOneOfTheBusinessScope` covers it).
- `BookkeepingStoreTest.anExpenseIsNoReservationCandidateNoFixedCostChargeAndNoTransfer` is unchanged: it never asked a reservation, only
  the four-argument `bookedSpending`, which still leaves expenses out. A new case in the same class covers the overload.
