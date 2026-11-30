# 84: transactions page with search, filters, paging and notes

The transactions page (`/transactions`) can be searched and filtered, shows what the filtered set comes to, and every transaction has
a page of its own where the owner's note is added, changed and removed. No migration, no new index, no new dependency.

## Decisions

- **Everything in the database.** `TransactionService.search` and `totals` build one parameterised `where` from a `TransactionFilter`
  (`where(...)`); every value is bound, none is joined into the text. Ordering is unchanged (`booking_date desc, id desc`, one extra row
  read to know whether *Older* follows), so the existing indexes `transactions_by_date` and `transactions_by_account_date` serve the
  page. `TransactionSearchTest.anAccountAndDateFilterAndAScopeFilterRunOnAnIndexWithoutSorting` runs `explain query plan` and
  fails on a temporary sort. `all(int)` is `search(none, page)`; `forAccount` is unchanged.
- **Search** is a case-insensitive substring of the trimmed phrase (cut at 100 characters, one phrase, not split into words) in
  `clean_counterparty`, `clean_description`, `counterparty_name` and `description`. `%`, `_` and `\` are escaped, so they match
  themselves. "Raw text" of the issue means the delivered counterparty and description, not the `raw` column (which holds the field
  names of the source and would match nearly every row).
- **ASCII case only.** SQLite `LIKE` folds ASCII letters. Folding accents needs a stored search column and a migration: #135.
- **Totals** come from one aggregate query over the same `where`: the count, the pending count, and the sums of **booked** amounts above
  and below zero, as integer cents (`Money.eur`). Pending rows are counted but not added, because a sync can still change or remove
  them; the page says how many were left out. A page and a template never add amounts (gotchas, #19). Until #96 (transfers) is merged,
  a transfer between own accounts counts as in and out.
- **The amount range is the size of the amount** (`abs(amount_cents)`); direction is a separate filter, with zero amounts in neither.
- **Filters are query parameters** (`q`, `account`, `scope`, `from`, `to`, `direction`, `min`, `max`, `page`), a plain GET form, no
  script. An empty one is no filter. A value that cannot be read (bad date, from after to, an amount `Money.parse` refuses or a negative
  one, min above max, unknown scope or direction, a non-numeric account) shows a message that names the field and **no list and no
  totals**, so a wrong filter never shows misleading numbers. An unknown numeric account matches nothing.
- **Links keep the filters.** `TransactionViews.href` builds every address (pager, quick choices) from what was typed, only the parts that
  are set, encoded by `UriComponentsBuilder`. The *Clear filters* link is `/transactions`.
- **Quick choices** are whole periods from `accounts.today()`: this month (first to last day), last month, and this year (1 January to
  31 December; no future dates are meant, the whole year is simply the period).
- **Phone width.** The search box and its button are always shown; the other filters are in a `<details class="filters">` that is open
  when one of them is set. At 360 px the fields stack in one column.
- **Account choice** lists all accounts, archived ones marked, because the list includes their history.
- **The transaction's page** (`/transactions/{id}`, nav *Transactions*) shows the clean counterparty and description, the amount, account,
  dates, status, source, reference, first and last seen (the age of the figure, hard rule 9), what the bank delivered, the raw record in
  a `<details>` with a wrapping `<pre>`, links to what refers to it, and the note form. This also covers #114 (the raw record).
  An unknown id is 404, as elsewhere.
- **Links to what refers to it** are read only: `ReservationService.closedAgainst` and `FixedCostService.matchOf`. They point to
  `/reservations#reservation-{id}` and `/fixed-costs#fixed-cost-{id}`, anchors added to those pages.
- **The note** is written through `TransactionService.setNote`, unchanged. A blank note removes it; *Remove note* posts an empty note.
  More than 1000 characters shows the page again with an error and the typed text kept; the stored note is untouched. `deliver`,
  `storeOne` and `deliverFromBank` are not changed: a note is in its own table and no delivery writes it (tested at the page too).
  The note and the search phrase are never logged (hard rule 11).
- Each row of the list links to its transaction page (also on an account's page).

## Not done

#135 accent-insensitive search, #136 search by IBAN and several accounts, #137 a back link that keeps the filters, #138 keyset paging.
The category filter comes with #88, export with #103.
