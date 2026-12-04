# #397 Sort the transactions table by a column

Part of M6 *simple and clear* (split out of #308). The owner chooses a header of the table on `/transactions` to sort it by date, counterparty or amount.

## Decisions

- **The sort is `TransactionSort`, not part of `TransactionFilter`.** The filter drives the totals, `isEmpty()` (the "filtered" state) and the export; none of
  them depend on order. `TransactionService.search(filter, sort, page)` is new; `search(filter, page)` and `all(page)` use `TransactionSort.DEFAULT`.
- **Query parameters** `sort` (`date`, `counterparty`, `amount`) and `order` (`asc`, `desc`), after the filters and before `page`. The default (date, desc) is left
  out, so today's addresses are unchanged. An unknown value falls back to the default without an error (as `OlderSort.parse`, #311): an order cannot make a figure wrong.
- **What is ordered by:** date: `booking_date`, then `id`, in the same direction. Counterparty: `lower(SHOWN_NOW)`, the expression the page shows; rows
  without one come last both ways. Amount: `abs(amount_cents)` (the size, as the min/max filter and #311). Every order ends with `booking_date desc, id desc`, so
  offset paging is stable.
- **First choice and flipping:** a column's first choice is newest first, A to Z, largest first; choosing the current column flips it, and any change goes to page 0.
- **Shown state:** `aria-sort` on the header and a visible word (*newest first*, *A to Z* …), never colour or an arrow alone.
- **One copy of the headers.** Below 64rem the `thead` is still visually hidden for tables without sortable headers; with them it shows as one wrapping line of the
  three sortable `th` (each link 44 px high), the other three stay hidden. From 64rem it is the normal header row. A `PageView` without a sort (the account page,
  #396) renders the plain headers exactly as before.
- **Export and totals ignore the sort.** `docs/contracts/transactions-csv.md` fixes the export in date order (hard rule 4); the export form has no sort fields.
- **No index, no migration.** The default order still uses `transactions_by_date` / `transactions_by_account_date` without a temporary tree. The counterparty and
  amount orders use a temporary B-tree; accepted (20,000 rows: a page under a second, tested).

## Assertions

No existing assertion was changed.
