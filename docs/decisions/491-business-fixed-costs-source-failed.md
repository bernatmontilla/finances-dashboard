# #491: tell the owner when the business-fixed-costs source fails two days in a row

The third source gets the same data-problem notification as the after-tax and the private-expenses source. `docs/product/PRODUCT.md`
(*Notifications*) already lists it; no wording changed.

- `DataProblemNotifier` has a fourth source step; `DataProblemFacts.businessFixedCosts()` maps the newest fetches
  (`BusinessFixedCostsService.recentFetches`, newest first) to attempts, so the streak rule is the one of the other sources
  (`DataProblemNotifier.streakStart`: a failure now, the first failure of the streak a calendar day earlier, no success between).
  A source that is not configured has no fetch rows and so sends nothing.
- The kind is the existing `SOURCE_FAILED` (one switch for all sources); the subject is `business_fixed_costs:<first failure>`, so a streak is
  one message and a later streak is another. The message names only the kind of source, never a reason, an amount or a cost name (hard rule 7);
  it links to `/settings#business-fixed-costs`. Text: `notification.sourceFailed.title.businessFixedCosts`.
- **Waiting for the fetch.** The daily run already waited for the business fetch before the checks. The check after *Sync now* waited only for
  the after-tax and private-expenses fetches, so a *Sync now* that started the business fetch would have been judged before it ended;
  `SyncNowCheck` now waits for it too (same bounded wait, `SyncScheduler.fetchWaitCap(...)` with the source's own time limit).
