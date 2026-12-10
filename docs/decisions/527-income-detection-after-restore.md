# 527: Income proposals are detected after a restore, an undo and the daily catch-up too

`FixedCostCatchUp.afterChange()` is the one catch-up after another database was swapped in (restore, undo), at start-up and in the daily
run without a sync. It now ends with `IncomeProposalService.detect()`, the order an import has: fixed-cost matching, fixed-cost proposals,
income proposals. Each step has its own try and logs only the exception class (hard rule 11), so one failing never stops the next.

- Detection only replaces derived data (`income_proposal`, `income_proposal_charge`); a rejection or an `income_choice` is never touched
  (hard rule 10), and running it twice stores the same rows.
- No new caller: the restore, the undo, `StartUpCatchUp` and `SyncScheduler` already call `afterChange()`, so all of them catch up income
  proposals now. The constructor of `FixedCostCatchUp` takes the income service as a third argument (a Spring bean, no configuration).
