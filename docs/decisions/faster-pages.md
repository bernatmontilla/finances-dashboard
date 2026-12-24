# Faster pages

The owner found the app slow at times. Measured on the demo set plus 6,000 invented transactions over three years, on one processor
core with the memory limit of the service, after a warm-up, the median of five visits:

| Page | Before | After |
|---|---|---|
| Today | 1.31 s (first visit after a start 6.9 s) | 0.33 s (4.1 s) |
| Forecast | 0.54 s | 0.13 s |
| Year in review | 0.47 s | 0.11 s |
| Month in review | 0.38 s | 0.11 s |
| Transactions | 0.19 s | 0.06 s |
| All 31 addresses measured, added up | 6.2 s | 2.1 s |

- **Connections are used again.** Today runs 687 statements and each opened the database file anew; SQLite then reads the whole schema again.
  That was more than half of the time. `GatedDataSource` now keeps at most four connections open. No pool library: HikariCP comes with
  Spring, but a restore must be able to close every connection at one moment, which is what `DatabaseGate` is for.
  - A kept connection holds no permit. A restore first takes every permit, then closes the kept ones, then swaps the file; a connection is
    kept or closed before its permit is given back, so none is missed. If one cannot be closed the restore stops before it touches anything.
  - What a holder leaves is ended when it closes: open statements are closed, an open transaction is rolled back, and a use after
    closing is refused, because the connection may be someone else's by then.
  - When the database file is deleted or replaced by hand while the application runs, the next use notices (the file's inode) and opens the
    file that is there now, so `/health` says so as before and nothing is written to a file that is gone.
  - While the application runs, `finances.db-wal` now stays next to the database, where it used to go away between reads. SQLite moves it into the
    database as it grows, and a normal stop removes it. Copying `finances.db` alone while the app runs was never safe (`docs/gotchas.md`).
- **Four reads no longer go through every transaction**: the first and newest booked day per account, the income of a month, and the outgoing side
  of the transfer proposals. Same answers, other SQL; no new index, so no migration.
- **Pages are sent compressed**: Today 36 KB becomes 6 KB, the stylesheet 127 KB becomes 27 KB. The zip downloads are left as they are.
  Compression can let someone who sees the size of the traffic and can make the owner's browser send searches guess at a page (BREACH);
  on an encrypted private network that was accepted.
- **The stylesheet is kept by the browser** under an address with a mark of its content (`StylesheetCaching`), because a page is not drawn before it is
  there. The script is not waited for, and tests fix its one tag, so it keeps its plain address. Spring's own versioned addresses look up every link on a page as a file: *Categories* and *Proposals* became slower than before.
- **Tried and left out**: working Today out once after a start, so the first visit is not the slow one. It saved about 0.2 s of 1.2 s on four cores
  and nothing on one.
- **Left**: Today still asks the same thing several times (149 different statements out of 687). Remembering answers within one visit
  would help a little more, at the price of one more place where a figure could be out of date.
