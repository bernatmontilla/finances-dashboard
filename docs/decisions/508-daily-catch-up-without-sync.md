# #508: the daily fixed-cost catch-up runs with `finances.sync.enabled=false`

Planning round 5, answer 3 (and round 6 on this issue): the daily run catches up the fixed costs **even without a sync**.
#378 left it following `finances.sync.enabled`, so an installation with the sync switched off matched and proposed only at start-up.

- **What the switch means now:** `finances.sync.enabled=false` switches off the bank sync, the three source fetches, the recording of
  Business available and every check of the daily run. It does not switch off the one step that depends only on today's date:
  `FixedCostCatchUp.afterChange()` (matching, then proposals). `SyncScheduler.start()` therefore still queues the daily run when the
  switch is off, and that run does only this step, then queues the next one. A failure is logged by its class only.
- **No new property.** The run still follows `finances.sync.time`. A scheduler built without a catch-up (older test constructors) starts
  nothing when the switch is off, as before.
- **The checks stay off.** The fixed-cost and goal check reads links the catch-up writes, but the owner asked only for the catch-up and
  the checks judge fresh data a switched-off sync does not fetch. *Sync now* still runs its checks (`SyncNowCheck` never read the switch).
- **Hard rule 10:** the step only adds (see #378); a second run stores nothing twice.
- **The test build** sets `finances.sync.enabled=false` in many page tests: the daily thread now exists there too, but it only wakes at
  the configured time (04:30) and does the idempotent catch-up, so no test depends on it.
- **Supersedes** the line "No new property. The daily step follows `finances.sync.enabled`" of `378-fixed-costs-at-start-up.md`.
