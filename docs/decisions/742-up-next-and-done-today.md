# 742: To do: "N done today" and "Up next"

The Categorise card on To do (`/review`, one at a time) shows how many rows were answered today and
lists the next inbox rows, as the picture `docs/product/design/to-do.html` does.

## Decisions

- **What "done today" counts** (`TransactionService.reviewAnsweredOn(day)`): distinct transactions
  booked on or after the inbox start date that have a hand category, a hand "no category", a
  "leave uncategorised" mark or a split whose `set_at` falls on that day in the clock's zone. Where the
  answer was given (card, list, several at once, the transaction's page) does not matter: no table
  records it, and a new one would need a migration for a small convenience count. A rule's category has
  no `set_at` and does not count; "Skip for now" stores nothing and does not count. Changing a hand
  category today also counts, because `set_at` is overwritten.
- **No migration.** The `set_at` columns exist and survive a backup and a restore.
- **Comparing `set_at`**: it is `Instant.toString()` with a varying number of fraction digits, so SQL
  only narrows by the date prefix of the day before (safe for any zone) and the day is decided in Java
  after parsing.
- **Up next** (`reviewInboxFrom`): at most 4 rows, the positions after the current one in inbox order,
  each a link to `/review?view=one&at=N` (a GET stores nothing). Absent when nothing follows.
- **The count is hidden at 0** ("0 done today" adds noise). It shows next to the progress words, and in
  the ended state and the empty-inbox state.
- **Layout**: one column below 64rem, side by side from there. The quick win stays above, as #725 decided;
  "See all N as a list" stays where it is (moving it into *Up next* is #769).

## Test changed on purpose (hard rule 3)

`ReviewPagesTest.theCardShowsTheNewestInboxRowWithItsProgressAndOnlyThatRow` asserted on the whole page
that the other rows were absent. They are now in *Up next*, so the assertion is narrowed to the card's
own `section`; the card still shows only the current row.
