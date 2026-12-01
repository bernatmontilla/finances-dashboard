# #60: the paid amount for next year's round

Closing a yearly reservation against a payment (#51) can start next year's round at the amount paid instead of the closed
round's amount.

- The service has `close(id, transactionId, usePaidForNextRound)`; the shorter forms delegate with `false`, so nothing else changes.
  The paid amount is `payment.amount().negate()` (whole cents). Over `Reserving.MAX_AMOUNT_CENTS` it is refused (`PAID_TOO_LARGE`)
  before anything is written: the owner's choice is not capped in silence.
- The next round is made by the same `insert` as before (anchored today at zero, `follows_id` set, `changed_at` null), so taking the
  paid amount is not a change by the owner and `reopen` still removes the round while it is untouched.
- The default depends on the picked payment: ticked, except when another closed reservation is already closed against it (a combined
  payment, whose full amount is wrong for one round). The page has no script, so it has two checkboxes with the same text
  (`usePaid`, ticked; `usePaidShared`, unticked) and CSS `:has()` shows the one that fits the picked radio (`data-shared`). The server
  decides which one counts (`ReservationService.closesAnother`): a browser without `:has` shows only the ticked box, which is right for a payment that closes nothing else; for a shared payment it is then the other box that counts, so the owner who wants the paid amount there needs `:has` (every current browser has it).
- Only a yearly reservation closed against a payment reads the boxes; anything else ignores them.
- Not here: the review line of the monthly review (#243), the forecast (stays as it is), keeping the box state after a refused
  close (#250).
