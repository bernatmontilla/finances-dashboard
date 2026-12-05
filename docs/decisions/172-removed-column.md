# 172: a `removed` column in the transactions CSV

## What and why

A private expense the bookkeeping tool stopped reporting is kept, not deleted (#117), and a pending bank row the bank stopped reporting is kept when
it has a note. Both are listed by the transactions page and exported, but the page does not count them (`no_longer_reported_at is null` in every
sum). The CSV had no way to say which rows these are, so a reader adding up the file by the contract got a different total than the page.

## Decisions

- **One column at the end, `removed`**, `yes` when `no_longer_reported_at` is set, else `no`, the yes/no flag of the contracts. It is read from
  `Transaction.noLongerReported()`; it does not change which rows are listed (removed rows were already exported).
- **"Adding it up like the page"** in `transactions-csv.md` now also leaves out `removed = yes`, and says a file without the column has none removed.
  This only describes the page's existing rule for the new column; no earlier column changed.
- **The data export zip** writes `transactions.csv` with the same writer, so it gets the column too; its contract points to this file.
- **Pinned header**: the two assertions of `TransactionExportTest` that pin the header and the column list gain `removed`; none was loosened.
