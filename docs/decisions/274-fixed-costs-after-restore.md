# 274: match fixed costs right after a restore or an undo

A web restore (`POST /settings/backup/restore/{token}`) or undo (`POST /settings/backup/undo`) swaps in another database. Fixed-cost
matching (`FixedCostService.matchPayments()`) and proposals (`FixedCostProposalService.detect()`) only ran after a sync or an import that
stored rows, so a charge that the restored transactions paid could show as still to come. `FixedCostCatchUp.afterChange()` now runs
right after `CategoryService.catchUpAfterChange()` (#145), in the same `try` of the controller.

- **Yes, a restore runs matching at once**, as #145 does for categories; a stale "still to come" breaks "the numbers shown are right".
- **Steps and order are an import's:** `matchPayments()`, then `detect()`, after the clean fields, transfers and categories are caught up.
- **A failure never fails the restore or the undo.** Each step is caught on its own and logs the exception class only (hard rule 11),
  with the messages the import and the sync already use. A failing match still lets `detect()` run.
- **The logger is in the new class.** `GuardTest` forbids a logger in `SettingsController`, and `FixedCostService` logs nothing.
- **Hard rule 10 is untouched:** `matchPayments()` only adds links (never moves one, leaves unticked and skipped months alone) and
  `detect()` only writes proposals and respects rejections. Reading the same data twice stores nothing twice.
- **A refused restore or undo runs neither step.** It runs on the request thread after the swap, so the next page shows the result.
- **`CategoryService.catchUpAfterChange()` is not changed**: its constructor is called directly by tests, and fixed costs do not belong
  in categories.
- **Not covered:** the command-line restore (the service is stopped) and a day that opens a match window without any sync: start-up runs
  no fixed-cost step either (filed as #378).
