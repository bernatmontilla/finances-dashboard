# 145: categorise transactions right after a restore or an undo

A web restore (`POST /settings/backup/restore/{token}`) or undo (`POST /settings/backup/undo`) swaps in another database. Rows the
rules had not looked at (`rules_checked = 0`) and rows without clean fields (`clean_version is null`, e.g. a backup older than #81 after
its migration) used to wait for the next start-up, sync or import. `CategoryService.catchUpAfterChange()` now runs right after the
swap: `CleaningService.rederive()`, `TransferService.recogniseAfterChange()`, `categoriseNew()`, the order of `start()`.

- **The clean fields are re-derived too.** `categoriseNew()` skips rows without them, so a migrated older backup would otherwise get
  nothing categorised.
- **The method lives in `CategoryService`, and the controller no longer calls `TransferService` itself.** Transfer recognition still runs
  exactly once per restore or undo, as #150 decided, so the #150 tests are unchanged. The transfer step goes through
  `recogniseAfterChange()` (not `recognise()` with a catch of its own), so its failure still logs under `TransferService` as before.
  `GuardTest` forbids a logger in `SettingsController`; the guard is unchanged.
- **A failure never fails the restore or the undo.** Each step is caught on its own; only the exception class is logged (hard rule 11).
  The next start-up, sync or import catches up.
- **Only `categoriseNew()`, never `apply()`.** A row the rules already looked at keeps the rule result the backup holds; hand choices,
  "no category" marks and splits are untouched (hard rule 10). Reading the same data twice writes nothing.
- **A refused restore or undo runs no step.** Runs on the request thread, after the swap returned, so the next page shows the result.
- **Not covered:** the command-line restore (the service is stopped; start-up runs the same steps), and fixed-cost matching after a
  restore (filed as #274).
