# #248 Transactions: filter by income source

Part of the M7 bundle #548. Left out of #121.

- **Which rows are a source's** is `IncomeAttribution` only, which is Java, not SQL. So the filter
  does not re-state the rule: `IncomeService.rowsOfSource(sourceId, from, to)` reads the incoming
  rows with the same `where` as the income page (`INCOMING_ROWS`) and the same attribution call, and
  returns their ids. A row is the source's on the transactions page exactly when it is on the income
  page, whether by payer or by hand link. A row the owner unlinked is not the source's.
- `TransactionFilter` holds the result as `incomeRows` (`IncomeRows(sourceId, rowIds)`); `where()`
  turns it into `t.id in (select value from json_each(?))` with one bound JSON list, so any number
  of rows is one parameter and nothing is joined into the text. The page, the totals and the CSV
  export share it like every other part. The form only carries `income=<id>`; the controller
  (`withIncomeRows`) resolves it for the page and for the export.
- The from/to dates of the filter also bound the attribution read. Rows are listed by booking
  date; the month an income row *counts for* does not move it (a June payment booked on 1 July is
  listed in July).
- An unknown source, or the built-in one the dashboard keeps itself (it has no payer rows of its
  own), is an error on the page ("this is not an income source"), never "no filter". The built-in
  source is not offered in the select.
- Left out: "other income" as a choice (it also depends on categories, rule 1 of #120), and the link
  from a source's figure on the yearly review to this filter (the year figure counts by the month
  a payment is meant for, the page lists by booking date; it needs its own decision).
