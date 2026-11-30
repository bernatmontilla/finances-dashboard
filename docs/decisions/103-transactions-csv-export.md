# Export the transactions as CSV (#103, first slice)

- Decision: the first slice is the transactions the page lists, with its search and filters, as one CSV file. The
  zip with the other tables (accounts, balance history, categories and rules, reservations, fixed costs, after-tax
  history) is #163: each table needs its own column decisions.
- The format is a public interface: `docs/contracts/transactions-csv.md`, named in hard rule 4 of `AGENTS.md`.
  Columns are only added at the end.
- A POST, like the backup download, with the typed filter as hidden inputs: `SameOriginFilter` checks non-GET
  requests, so a page of another site cannot start a download of the owner's data. A filter that cannot be read
  redirects to the page, which shows the errors; it never exports "everything" instead.
- Streamed: keyset batches of 200 on `(booking_date desc, id desc)` (`TransactionService.exportBatch`, the page's
  `where` unchanged), the category, split and transfer views of a batch read in one or two queries each. No offset,
  so many rows on one day are never skipped or repeated, and no database connection waits on a slow browser. Written
  only to the response: not to disk, not to `<data>/tmp/`, not to the log (hard rules 10 and 11).
- Numbers: `Money.plain()` (decimal with a point) plus the whole cents, because a spreadsheet may round a decimal.
- Formula guard: a text field starting with `=`, `+`, `-`, `@`, tab or CR gets a leading `'`. Numeric columns are
  never guarded, so `-12.34` stays a number.
- UTF-8 with a byte-order mark: the acceptance check is "opens in a spreadsheet", and a common spreadsheet misreads
  accents without it.
- Pending rows are included (`status`), because the page lists them; its totals leave them out and so does the sum
  rule in the contract.
- "Raw description" of the request is the delivered counterparty and description (as in #84), not the stored
  `raw` record.
- Classes live in `finances.backup` (already a `risk:high` path); a new package would need a `labeler.yml` change.
- Skipped: notes of split parts, an export of the review inbox (use the account filter).
- Accepted: each batch is its own read, with no shared snapshot (no connection is held while bytes go to the browser). A
  bank sync that runs during a large export can take over a pending row and move its booking day, so that row may be
  missing from that file (never duplicated). Export again after a sync to be sure; the file's sums then match the page.
