# #54: search and page the close picker beyond its window

The close page (#51) offers booked spending from 60 days before the earlier of today and the due date up to today, 100 rows at
most. `docs/decisions/51-close-against-transaction.md` calls the search that widens it "issue #59"; the issue is #54.

- **One page, one form.** `GET /reservations/{id}/close` gets a plain GET search form (a phrase `q`, days `from` and `to`, no
  script), always shown, also when the default list is empty. With `q`, `from`, `to` and `page` all absent or blank the page is
  exactly the picker of #51 (same list, same order, same limit). Anything else is a search; `page` alone is a search too.
- **The service fixes what is searched.** `ReservationService.searchPayments(id, text, from, to, page)` takes the scope from the
  reservation and ends at today: a blank `to`, or one after today, means today, so a row booked after today is never offered. The
  rows are those of `TransactionService.bookedSpending(Scope, LocalDate, LocalDate, int)` (booked, spending, not a transfer, not a
  bookkeeping account, still reported; archived accounts of the scope count), through the new
  `bookedSpending(Scope, TransactionFilter, int)`. That one reuses `where(filter)`, so the phrase matches as on /transactions
  (accents and case ignored, an IBAN start, cut at 100 characters, `%` and `_` literal), and pages with the same order and
  `PAGE_SIZE` (50). Only the text and the days of the filter count; the scope and the direction are set inside.
- **Newest first, not likely first.** A search is a lookup in history, so it is not re-sorted by `likely`. Each row still gets
  `likely` and `alreadyCloses`, worked out as in `paymentCandidates`; the "taken" query (payments another closed reservation is
  closed against) is one private helper used by both.
- **Paging** shows Newer and Older links (`transactions.newer`, `transactions.older`, the `.pager` of the transactions page). Their
  addresses keep only the parts that are set. A negative or non-numeric page is page 0; a page past the end shows
  `reservation.close.search.none` and a Newer link. No total is counted.
- **Wrong input** (an unparsable `from` or `to`, or `from` after `to`) gives status 400 with the matching
  `transactions.filter.error.*` message, no list, the form as typed and "Close without a payment" still there. The first error
  found wins (from, then to, then the order).
- **POST is unchanged**; after a refusal the page shows the default list. A closed or unknown reservation is 404 for a search too.
- **No log line holds the phrase**; no migration, index or dependency was added.
