# 378: fixed-cost matching and proposals at start-up and in the daily run

#274 caught up fixed costs after a web restore or undo. Two moments were left: a **command-line restore** (the service is stopped, so
nothing runs until the next start-up) and **a new day** that opens a 7-day match window on an installation that never syncs or imports.
The owner decided yes (planning round 5, decision 3).

- **One start-up thread, one order.** `finances.sync.StartUpCatchUp` runs `CategoryService.startUpPass()` (clean fields, transfers,
  category rules) and then `FixedCostCatchUp.afterChange()` (`matchPayments()`, then `detect()`). Proposals read `is_transfer` and the
  clean counterparty columns, so they must come after the first pass, not beside it on a second thread.
- **The thread keeps the name `categorise-transactions`.** Three page tests join it before they set rows up.
- **The test build does not start it.** CI went red once: `HeadlinePagesTest` failed in its own setup with `SQLITE_BUSY` on an insert.
  Cause: every `@SpringBootTest` context fires `ApplicationReadyEvent`, so this thread starts in each of them, and a page test that
  inserts its own rows the moment its context is ready races it for SQLite's one writer. The fixed-cost steps made the thread's writes
  longer than the old pass, so the window got wide enough to hit; the other page tests that do not join the thread had the same race
  all along. `finances.start-up-catch-up.enabled` (default `true`; the application never sets it) switches the thread off, and
  `src/test/resources/config/application.properties` sets it to `false` for every context of the test build. `StartUpCatchUpTest`
  covers the start-up itself with `runOnce()` and with `start()` (on and off). A longer busy timeout would only have hidden the race.
- **The real start-up and a request that writes** (*Sync now* right after a restart): the pass runs once, on one thread, as a series of
  short transactions. `FixedCostService.matchPayments()` takes the writer first and holds it while it computes (as after every sync or
  import), so a request's write waits for it at most the 5 s busy timeout of `DataConfig`; the matching reads only the months around
  open occurrences (issue #69), so on a personal history that is milliseconds. Not measured on a large history.
- **`CategoryService.start()` became `startUpPass()`**, synchronous and without its own `@EventListener`; the messages and catches are
  unchanged. `StartUpCatchUp` lives in `finances.sync` because that package already depends on `accounts` and `categories`
  (`FixedCostCatchUp` cannot call `categories`: a package cycle), and #274 keeps fixed costs out of `CategoryService`.
- **Daily run:** `SyncScheduler.runOnce()` calls `FixedCostCatchUp.afterChange()` after the bank sync and before the checks (so
  `FixedCostGoalNotifier` sees the new links and does not report a booked charge as missing), **unless** the sync was `DONE` with
  `ok() > 0`: then `BankSyncService` already ran both steps and a second `detect()` would only cost a second read of the history on a
  small machine. It runs when the sync was `NOT_CONFIGURED`, `BUSY`, failed or threw. A failure is logged by exception class only and
  never stops the checks or the next run.
- **Only the fixed-cost steps run daily:** they alone depend on today's date.
- **No new property.** The daily step follows `finances.sync.enabled` like the rest of the daily run; the start-up pass always runs.
- **Hard rule 10 is untouched:** matching only adds links (never moves one, leaves unticked and skipped months alone), `detect()` respects
  rejections, and a second pass stores nothing twice (tests).
- **Old `SyncScheduler` constructors** delegate with no catch-up (`null`), so every existing test keeps compiling and behaving as before.
- **Left out** (filed): daily catch-up with sync switched off (#508), the other derived-data steps daily (#509), `CleaningService.start()`'s
  own concurrent thread (#510).
