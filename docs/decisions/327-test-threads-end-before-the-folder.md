# Test threads end before the temp folder goes (#327, M7 bundle #555)

- The failures (the owner's three cases: `SyncSchedulerDataProblemsTest`, `SyncSchedulerFixedCostsTest`,
  `SyncNowCheckTest`, all "Failed to delete temp directory … data" in JUnit's `@TempDir` cleanup): a test
  starts a fetch, a check or the daily run, finishes without waiting for the thread, and the thread
  still writes to the data folder when JUnit removes it. `BankHarness.close()` also deleted the folder
  without stopping anything, and ignored what it could not delete.
- `stopAndAwait(Duration)` (package-private, for tests) on `AfterTaxService`, `PrivateExpensesService`,
  `BusinessFixedCostsService`, `SyncNowCheck` and `SyncScheduler`: `shutdownNow()` then
  `awaitTermination`. Production still uses `stop()` as before; no behaviour of the application changes.
- `BankHarness.own(service)` registers a service a test built itself; `close()` stops everything
  registered (and the harness's own `PrivateExpensesService`), newest first, waits up to 10 seconds for
  each, and only then removes the folder. A thread that does not end fails the test with a message
  instead of leaving the folder to a race. `close()` is safe to call twice.
- The three test classes wrap their services in `h.own(...)`. `StopAndAwaitTest` shows each method ends
  a thread that is waiting for a hanging source, and that the harness does it before removing the folder.
- Left out: closing the cached Spring contexts of finished page-test classes and the static
  `HttpClient`s. The issue says it only reduces load and noise (#324 already filters the log captures);
  closing a context other classes still use would break the cache. File a new issue if the build's
  memory or time needs it.
