# The application waits for its own threads when it closes (#796)

- Problem: `DemoBankFlowTest` failed about one build in three, in the class clean-up, with
  `NoSuchFileException` on `finances.db-shm` (third time after #735 and #779). The delete of #735 runs after
  Spring closed the context, so the order was right.
- Cause (candidate 2 of the issue: a connection that outlives the context). Every `@PreDestroy` of a service
  that owns a thread in `finances.sync` called `executor.shutdownNow()` and returned. `shutdownNow()` only
  interrupts; a thread that is in the middle of a database call keeps its SQLite connection until the call
  returns. `DemoBankFlowTest` links a bank in its last two tests, and the link queues `SyncNowCheck.afterLinkSync()`
  (`BankController`), whose thread `sync-now-check` runs the data-problem check (reads of `finances.db`) in the
  background. When the class ended, the context closed while that check was still reading, the delete walked the
  folder, and SQLite removed `-shm` when the check's connection closed.
- Evidence: `TemporaryDataFolderTest.afterTheContextIsClosedNoThreadOfTheApplicationIsLeftAndTheFolderGoes`
  queues the two checks and closes the context. On the old code it fails with *A connection to the database is
  still open: finances.db-wal is still in the data folder* (a connection of `sync-now-check` was still open after the
  close); with the fix it passes. Candidates 1 (extension order: Spring's `afterAll` runs first, as #735 says) and 3 (a second
  application) were not the cause.
- Fix:
  - `ExecutorStop` (`finances.sync`): shut down, then wait for the thread, at most 10 s. A thread that is still
    running after that throws `IllegalStateException` naming the thread (no amount, IBAN or token). Spring logs a
    failed `@PreDestroy` and goes on closing, so the failure is a log line plus the next point.
  - The `@PreDestroy` of `AfterTaxService`, `PrivateExpensesService`, `BusinessFixedCostsService`, `SyncNowCheck`,
    `SyncScheduler` and `WeeklyDigestScheduler` use it. The two schedulers' threads need the object's lock to end
    (`scheduleNext`), so they wait outside the lock.
  - `TemporaryDataFolder.delete` refuses a folder in which `finances.db-wal` or `finances.db-shm` is still there:
    after a clean close SQLite has removed both, so one that is still there means an open connection. It throws at once
    with that said, so the failure no longer depends on the moment a connection closes. It does not retry, wait or
    ignore anything.
- `ExecutorStopTest.everyClassThatOwnsAnExecutorWaitsForItInItsPreDestroy` reads every class under `src/main/java` that has both `Executors.new` and a
  `@PreDestroy`, so a new service with a thread that only calls `shutdownNow()` is found by the build (a class that makes its thread another way is not). `StartUpCatchUp` is a one-off thread that is off in tests and was not changed.
- Nothing else changes: no pool, no change to how production opens SQLite. The shutdown of the application now takes as
  long as its running checks, at most 10 s per thread and six threads one after the other (usually milliseconds); systemd's default stop timeout of 90 s covers that.
- `TemporaryDataFolderTest.afterTheContextIsClosedNoThreadOfTheApplicationIsLeftAndTheFolderGoes` guards the fix but is not a guaranteed reproducer on the old code (it fails only when the check has opened its connection at the close); the deterministic proofs are the other tests.
