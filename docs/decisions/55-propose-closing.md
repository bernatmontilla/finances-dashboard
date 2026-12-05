# 55: propose closing a reservation when a matching transaction arrives

Part of the M7 bundle for the reservation close page (#553). The close page (#51) already marks a *likely* payment; this shows it on the
reservations page, so the usual case is one tap.

## Decisions

- **One rule, no second matcher.** The proposal is the first entry of `paymentCandidates` that is likely (the #51 rule: amount within a
  tenth, booking date within `LIKELY_DAYS` = 14 of the due date, through the existing `isLikely` and `amountGap`) and does not already
  close another closed reservation. The order is the picker's: closest amount, closest date, lowest id. A row linked to a reservation that
  was reopened has no link left, so it can be proposed again.
- **Derived on read, never stored**, like transfer proposals (148) and debt link suggestions (287). `ReservationService.proposedTransaction(id)`
  and `proposals(scope)` only read; a GET of `/reservations` writes no row to any table (tested by counting every table before and after).
- **At most one proposal per open reservation, none for a closed one.** A yearly reservation's next round is due a year later, so it has
  none until its own window opens.
- **No new write path and no new route.** The button posts `transaction=<id>` to the existing `POST /reservations/{id}/close`, so every
  check of `close` applies. A stale page (already closed, row gone, row turned into income) gets the existing refusal with status 400.
- **Yearly:** the proposal form carries a visible, checked `usePaid` box with the existing text; the server still decides between `usePaid`
  and `usePaidShared` by whether another reservation is closed against the row. A proposed row never closes another reservation, so only
  `usePaid` is needed.
- **The line is visible, not in the folded menu**, marked with a sign and a word ("Looks paid:"), never colour alone. The button has an
  accessible name that carries the reservation's name, because several rows may each have a button.
- **The overview, the edit page and the close page are unchanged**: `ReservationViews.row(standing)` passes no proposal; only
  `group(...)` for the reservations page takes the map. `Row` keeps its old nine-argument constructor beside the new one.
- **Texts** are in `messages.properties` (`reservation.proposal.*`); one sentence in the `reservations.intro` help says a likely payment is
  proposed and nothing closes by itself. No separate help key was added: the intro is the one place the help lives.
- **Demo:** a private reservation "Example Insurance yearly" (240.00, due in 5 days) and a booked 240.00 premium to Example Insurance two
  days ago on the private current account, so the demo page shows a proposal.

## Cost

Each open reservation costs one `bookedSpending` query (at most `MAX_CANDIDATES` = 100 rows) and one query for the taken payments, per view of
the reservations page. A person has a handful of open reservations, so this stays small on the reference machine; the close page does the
same work for one reservation.

## Left out

- Proposing for the business scope's bookkeeping rows: they are excluded from `bookedSpending` at this point, so never proposed.
- A proposal on the overview, in a notification or in the weekly digest (the page is where the owner closes things).
- A way to dismiss a proposal: it disappears when the row no longer fits, or when the reservation is closed; "Other payments" is the way out.
- Proposals beyond the picker's window (60 days before the earlier of today and the due date, up to today).
