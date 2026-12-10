# 522: one shared snapshot for the standalone transactions CSV

Follow-up of #217, which gave the zip one snapshot and left this file out; it reverses the "each batch is its own read" line of #103.

- `TransactionExport.write` runs all its batches inside one `TransactionTemplate` (WAL: the reader sees the committed state of its first read for the
  whole file and never blocks a writer; a sync or an import keeps running and lands in the next export). Ended with `setRollbackOnly`, nothing is written.
  Same pattern and same reasons as `docs/decisions/217-export-snapshot.md`.
- `writeInSnapshot` is the same body without its own transaction, for `DataExport`, which already reads inside one (the transactions file is the first
  entry of the zip). Only one place opens the transaction either way.
- The trade-off of #217 applies: one connection (one `DatabaseGate` permit) is held until the file is written, so a restore started meanwhile waits up to
  its 30 s and then says *busy, nothing changed*. One user on a private network, a file of a few MB: acceptable. Batches of 200 keep memory low.
- Consequence for the file: a pending row that a sync takes over during the download no longer goes missing; the sums match the page as it was when the
  download started.
- Unchanged: the columns, their order, the batches, the stream straight to the response, the `IOException` wrapped inside the callback and unwrapped
  outside. `docs/contracts/transactions-csv.md` needs no change.
