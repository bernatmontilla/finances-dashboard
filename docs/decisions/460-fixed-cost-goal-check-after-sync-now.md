# 460: the fixed-cost and goal check after Sync now

The owner decided in planning round 5 (point 4, `plan-round-5.md`) that the checks also run after *Sync now*,
never at start-up. #413 built the path for the data-problem check; this adds the fixed-cost and goal check (#321)
to it.

- `SyncNowCheck` keeps its one thread, one pending flag and one bounded wait. After the wait it runs
  `DataProblemNotifier.check()` and then `FixedCostGoalNotifier.check()`, the order of the daily run. Each is in its
  own try and logs only the class of an exception (hard rule 11), so a failure in one does not stop the other.
  An interrupt while waiting skips both.
- The fixed-cost and goal check does not read the fetches, but it waits for them anyway: one wait for both checks
  keeps one thread and one pending flag, and the wait is bounded.
- Once per event needs nothing new: the subjects of #321 and the insert-or-ignore in `NotificationService.send` and
  `openGoalEpisode` make a check after *Sync now* followed by the daily one send one message.
- The package-private 5-argument constructor stays (no fixed-cost notifier, skipped when `null`), so existing tests
  are unchanged. The Spring constructor takes the notifier.
- It does not depend on `finances.sync.enabled`, as in #413.
- Accepted race: a *Sync now* check running while the daily run checks could send a price or missing-charge message
  twice, because `send` checks and then stores (the race #413 accepted). Goal episodes cannot split.
- Money warnings after *Sync now* are #485; a check after a bank link's first sync or a source's *Test* is #486.
