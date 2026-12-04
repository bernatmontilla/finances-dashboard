# 413: the data-problem check also runs after *Sync now*

Owner decision (planning round 5, M7, on the issue): the data-problem check also runs after *Sync now*; not at start-up. Messages stay once
per episode. #460 does the same for the fixed-cost and goal checks.

## What was built

- `SyncNowCheck.afterSyncNow()`, called by `BankController.syncNow` after every `POST /sync` (whatever the summary: the after-tax and
  private-expenses fetches start without a bank).
- It returns at once. The check runs on its own daemon thread (`sync-now-check`): the same bounded wait as the daily run for the two fetches
  (`SyncScheduler.fetchWaitCap` and `SyncScheduler.waitUntil`, now shared), then `DataProblemNotifier.check()`. The check runs even when the
  wait ran out; an interrupt (the application stopping) skips it.
- At most one check is pending (an `AtomicBoolean`): it polls `idle()`, so it covers fetches a second click started while it waits. The flag is cleared when the wait is over, before the check runs, so a click during the check queues the next one (the single thread keeps them in turn) and no fetch goes unjudged.
- Independent of `finances.sync.enabled`: *Sync now* works with the daily run off.
- A failing check logs only the class of the exception (hard rule 11) and never reaches the controller.
- Once per episode needs nothing new: every message goes through `NotificationService.send`, which sends an event once.

## Left out

- Money warnings after *Sync now*: #485. Check after a bank link's first sync or a source's *Test* button: #486. Start-up: rejected by the owner.
- #460 adds the fixed-cost and goal checks to the same path; whichever lands second extends `SyncNowCheck`.

## Differences from the spec

None. `SyncScheduler`'s daily run keeps its order and behaviour; only the wait helper moved into static methods. The page test is a new small
class (`SyncNowCheckPagesTest`) instead of an extension of an existing one, so no existing assertion changed.
