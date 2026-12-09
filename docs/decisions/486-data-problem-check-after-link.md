# #486: the data-problem check runs after a bank link's first sync, not after a source's Test button

Planning round 6 (the recommended option): yes after a bank link's first sync, **no** after a source's *Test* button, because a test is
not a failure that lasted two days (and it already shows its own result).

- `SyncNowCheck.afterLinkSync()` queues the **data-problem check alone** on the same background thread, after the same bounded wait for the
  fetches. Not the money-warning or the fixed-cost and goal check: the owner's answer names the data-problem check only. It is called by
  `BankController` after a sync of the link flow (`SyncTrigger.LINK`): creating an account from the link, attaching one, and the callback of a
  renewed consent when it re-attached accounts and synced them. A callback that only offers accounts ran no sync and checks nothing.
- **Pending flags.** *Sync now* and the link have one flag each. A link check while a *Sync now* check is pending queues nothing (that one runs
  the data-problem check too). A *Sync now* while a link check is waiting queues its own, because the link check would not run the other two.
- Messages are still once per episode (`NotificationService.send`), so a link check and the daily run on the same failure streak send one message.
- `BankPagesTest` pins where it is called: not after the first callback, once after *Create and sync*, not after *Sync now* (it has its own),
  once more after the renewed consent's re-attached accounts.
