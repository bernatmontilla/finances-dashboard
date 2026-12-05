# #53: change or remove the payment of a closed reservation

A reservation closed against a payment (#51) kept that link until it was reopened, and reopening a yearly reservation deletes its next
round (and is refused once the owner edited that round). The owner can now pick another booked payment, or remove the link, without
reopening. Nothing else changes.

- `ReservationService.changePayment(id, transactionId)` refuses in order: unknown (`NOT_FOUND`), open (`NOT_CLOSED`), then, when a
  transaction is given, the same checks as closing (`checkPayment`: not found, not booked, not spending, other scope or bookkeeping
  account; archived accounts of the scope count). `null` removes the link. The only write is `transaction_id`: `closed_at`,
  `changed_at`, amount, due date, anchor and `follows_id` stay, so the monthly review keeps the month it was closed in.
- The next round (`follows_id = id`) is never read or changed, also when #60 started it at the old paid amount: that amount was a
  choice made at closing, and the page says the next round stays as it is (for a yearly reservation, that its amount can be edited).
- The same payment again, and removing a link that is not there, are accepted and change nothing. Several reservations may share one
  payment, as when closing.
- The page lists `paymentCandidates(id)` unchanged (same window, limit, order, "already closes another reservation" flag). The current
  payment is shown at the top as the closed list shows it and its radio is pre-checked when it is among the candidates; outside the
  window it is still shown at the top and Cancel keeps it. "Remove the link" is a separate form posting a blank transaction and is
  there only while a link exists. No script, no "use the paid amount" boxes (nothing is closed or started here).
- The radio list is one fragment (`fragments :: paymentChoices`) used by the close page and this page; the close page renders as before.
- The address is `/reservations/{id}/link`, not `/payment`: `GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope` refuses a Java
  string that contains "payment", which includes a route, a view name and a model attribute (the view is `reservation-link`). The
  texts are `reservation.payment.*` in `messages.properties`, which the guard does not read.
- An open or unknown reservation is 404 for both GET and POST (`closedOne`, as `openOne` for the open ones); a refusal shows the page
  again with the reason and status 400. The route goes through the existing same-origin filter.
- Not here: a search for older payments on this page (the close page has one, #54), changing a closed reservation's amount or due date,
  and anything in the data export (the column `transaction_id` is the same one).
