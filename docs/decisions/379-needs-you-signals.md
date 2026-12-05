# 379: more signals for the overview's Needs you card

The owner's answer (planning round 5): the card adds two items, a stale after-tax or private-expenses source and the splits that need review (#154, built first in this
pull request); the notification log stays in Settings. No migration, no dependency, no script; no message of an existing item changed.

- **The splits item** is the one of #154 (`#split-review`): a count of rows, no age.
- **A stale source** is an item of its own, `#stale-after-tax` and `#stale-private-expenses`, each with the sign, one sentence ("The after-tax source is out of date."), the
  *Stale* mark with the reason of the headline's own mark (`AccountViews.stale(AfterTaxService.standing())`, `PrivateExpensesViews.stale(...)`: the one rule `Freshness.afterTax`,
  so a failed newest fetch, an old `as_of` and a held-back answer read the same everywhere), and a link to its section in Settings. Both read the stored answer only: no GET asks a
  source. A source that is not configured or never stored anything is not stale, so it shows nothing.
- **Why the mark stays on the headline too:** the headline's number is the figure; the item is the call to act. The reason is not worked out a second time.
- **Not here:** the business-fixed-costs source (the owner named two), the notification log (stays in Settings), and a count of sources.
- The empty-card condition is one `th:with` variable (`needsNothing`), so a card with only these items is not called empty.
- Tests: `OverviewPagesTest` (after-tax fresh, stale, fresh again), `PrivateExpensesPagesTest` (the failing source shows on the overview).
