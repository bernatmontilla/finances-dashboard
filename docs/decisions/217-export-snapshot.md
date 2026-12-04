# 217: one shared snapshot across all CSV export files

Follow-up of #163, which read each table on its own ("no shared snapshot", same trade-off as #103).

- **One transaction around the whole zip.** `DataExport.write` runs inside a `TransactionTemplate`; every service reads through `JdbcClient` on
  the same data source with the default `PROPAGATION_REQUIRED`, so all reads join it. The database is WAL, so the reader sees the committed state
  of its first read (SQLite's deferred `BEGIN`) for the rest of the zip, and never blocks a writer: a sync or an import keeps running and
  lands in the next export. Not `VACUUM INTO` and not a buffer: that would put a copy on disk, against #163's "nothing in `<data>/tmp/`".
- **Not `readOnly(true)`:** Spring would call `Connection.setReadOnly` on an open sqlite-jdbc connection. A plain transaction is ended with
  `setRollbackOnly`; a test proves the export writes nothing (`total_changes()` stays 0).
- **The trade-off this reverses:** #103 and #163 held no connection while bytes go to the browser. Now one connection (one `DatabaseGate`
  permit) is held until the zip is written. A restore started meanwhile waits up to its 30 s and then says *busy, nothing changed*, which
  `DatabaseGate.exclusive` already does safely. The gate's semaphore is fair, so while a restore waits, other new connections (page views, *Sync now*) queue behind it for the same time; bounded, and rare for one user. A stalled download keeps the connection and the WAL reader until the server times the write out; #523 would remove that. The WAL file cannot be reset while the export runs and is checkpointed afterwards. Writers are
  not blocked. One user on a private network, a zip of a few MB: acceptable.
- **Unchanged:** the 35 entries, their order, the columns, the batches of 200 (memory stays low inside the transaction) and the stream
  straight to the response. A failure half way still leaves a broken zip; the `IOException` is wrapped inside the callback and unwrapped
  outside, so `SettingsController` behaves as before.
- **Contract:** one bullet added to `docs/contracts/data-export-csv.md` (all files from one committed state). Stricter, backwards compatible.
- **Not done (filed):** the same for the standalone transactions CSV (#522), and writing the zip to a temp file first (#523, reverses
  "nothing on disk").
