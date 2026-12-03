# 423: the suggestion scan works the category out once and stops at a date window

Follow-up of the review of #410 (#310). `CategoryService.suggestions` read history newest first until every
counterparty on the page had two usable rows. A counterparty that was never categorised meant reading the whole
history on every `GET /review` and `GET /review/accept-all`, and each row worked out the category subquery twice
(select list and `where`). The cost grew with every year of history on the small reference machine.

## Decisions

- **Category once.** The scan selects `SUGGESTION_CATEGORY as category_id` once and no longer filters on it in the
  `where`. A row with a null category is skipped in Java. The keyset (`booking_date desc, id desc`, index
  `transactions_by_date`) moves on from the last row read whatever its category, so a batch of only uncategorised
  rows does not end the scan. (A wrapped SQL subquery was not used: SQLite's flattener may copy the expression back
  into the `where`.)
- **Window.** History is the rows booked on or after `SUGGESTION_HISTORY_YEARS` (2) years before the oldest booking
  date among the page rows that have a key (`LocalDate.minusYears`; 29 Feb goes to 28 Feb). The floor is
  `t.booking_date >= ?` in the scan. The scan ends on an empty batch or on the existing two-usable-rows stop.
  The oldest date comes from the first query (`t.booking_date` added to its select): no extra query.
- **Why two years.** A yearly payment normally keeps two earlier rows inside the window, so it still gets a suggestion
  and an "also" candidate (if a payment drifts a few days later in the calendar, the older one can drop out and the
  suggestion comes without the "also"). The window is anchored on the oldest page row, not on today, so an owner who moves the inbox
  start date far back still gets two years of history before each row.
- **The only loss** is a suggestion whose only source is a categorised row older than the window.
- **The owner can change it:** the constant `CategoryService.SUGGESTION_HISTORY_YEARS`. It is not a configuration
  property.
- Unchanged: same counterparty (`RuleMatcher.fold` + scope), category order, archived and wrong-scope categories
  passed over, reading outside a write transaction, nothing stored or cached, no new log line.

## After deploy

Time `GET /review` on a page with a counterparty that has no categorised history, before and after the update
(browser dev tools).
