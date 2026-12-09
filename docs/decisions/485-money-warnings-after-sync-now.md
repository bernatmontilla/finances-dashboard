# #485: the money-warning check runs after *Sync now* too

Planning round 6 (the recommended option; round 5, answer 4): *Sync now* runs the money-warning check like the other checks, still **once
per episode**.

- `SyncNowCheck` (the background check after *Sync now*) calls `MoneyWarningNotifier.check()` between the data-problem check and the fixed-cost
  and goal check, the order of the daily run. Each check is tried on its own: one that throws is logged by its exception class only (hard rule
  11) and stops neither the others nor the next call.
- **Once per episode** needs no new code: `NotificationService.send` sends an event once, a budget's subject holds its month and a figure
  below its line is one episode, so *Sync now*, a second *Sync now* and the daily run on the same state send one message
  (`SyncNowCheckTest.aMoneyWarningAfterSyncNowAndTheDailyCheckSendTheEventOnce`).
- Never at start-up, and not tied to `finances.sync.enabled` (like the other checks after *Sync now*).
- The check reads the figures after the fetches ended or the bounded wait ran out; a part that is still stale sends the message without its
  amount (#463, hard rule 9), as in the daily run.
