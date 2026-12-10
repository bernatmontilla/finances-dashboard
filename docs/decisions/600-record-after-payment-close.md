# 600: Record Business available after a reservation is closed from a payment link

Planning round 6: confirm with a test that every close path records; if it does, close the issue with that test as the proof. It does, and
nothing needed to change in the code.

## What was checked

- A reservation is closed in one place: `POST /reservations/{id}/close` (`ReservationsController.close`), with a blank `transaction` (no payment)
  or a booked payment, with or without *use the paid amount* for a yearly reservation. All of them reach `record()` after a successful close.
  There is no close on a transaction page: the transaction page only lists the reservations closed against it (`closedAgainst`), and the
  payment is chosen on the close page of the reservation itself.
- `POST /reservations/{id}/link` (move or remove the payment of an already closed reservation, `ReservationService.changePayment`) writes only
  `transaction_id`: the reservation stays closed, so nothing reserved and neither headline number moves. There is nothing to record there, and a
  test asserts that the number is the same before and after.
- Nothing else writes `reservation`: the service's other writers (`create`, `update`, `setReserved`, `close`, `reopen`, `remove`) are each called
  only from `ReservationsController`, and each is followed by `record()` (`everyOtherSuccessfulReservationChangeRecordsTodayToo` and, for a payment
  and a yearly round, the new tests of `HeadlinePagesTest`).

## Tests

`closingAReservationAgainstAPaymentRecordsBusinessAvailableLikeEveryOtherWayOfClosingIt`, `closingAYearlyReservationAgainstAPaymentRecordsTheNextRoundToo`
and `movingOrRemovingThePaymentOfAClosedReservationChangesNothingThatNeedsRecording` in `HeadlinePagesTest`. The test's cleanup now deletes
`reservation` before `transactions` (a closed reservation points at a payment).

## Left out

Nothing.
