# 681: The private-expenses source address changes

Built from issue #681 on top of `45-after-tax-source-change.md`, `625-fetch-list-source.md` and `626-business-fixed-costs-source-change.md`. Release level: minor.

## What it does

When `finances.outbound.private-expenses.url` changes its scheme, host or path, fetching is **held**: nothing is requested, no fetch is recorded and the
source shows as stale (reason: *the source's address changed*). The stored expenses stay counted exactly as before. Settings > Private expenses source,
the overview's *Needs you* and the transactions page's age line say so, with the count of counted expenses and the date of the answer they came from.
The owner has two answers:

- **Same source**: fetching goes on with the usual removal guard.
- **Another source** (a confirm page, then a POST): every counted expense on the bookkeeping account gets `no_longer_reported_at`, so it drops out of
  spending, budgets and reviews. Nothing is deleted; category, split, note and advances stay. The next fetch asks from the start of last year.

The fetch list marks fetches made from the earlier address *from the previous source*. No notification is sent (as #45).

## Decisions

- **One rule of "which source".** `SourceFingerprint.of(URI)` (#626); `PrivateExpensesClient.sourceFingerprint()` delegates to it.
- **One stamp for the whole answer.** `private_expenses_state.source_fingerprint` (migration `V63`, SQL, nullable) says which source the applied answer came
  from; `transactions` gets no column. **Held** = the state row's fingerprint is not null and differs from the configured one. Null reads as the current
  source, so the claim at start and the first fetch can run in either order. With no address nothing is held.
- **Held fetches are not recorded.** The `outcome` check of `V21` allows only ok, failed and guarded, and changing it needs a table rebuild. No fetch row also
  means no notification (notifications are built from fetch rows), which is what the owner asked for. `start`, `test`, `fetchEverything` and `confirm` return
  before any request; the last three answer `Result.SOURCE_CHANGED`, shown as a Settings notice.
- **Stale while held.** `standing()` returns `Stale(SOURCE_FAILED, …, "source_changed")` (a new own reason code), because the expenses are still counted and
  the stale mark is what tells the owner.
- **Same source** stamps the state row and every fetch row with the current fingerprint in one transaction; idempotent; no confirm page; one INFO line, no address.
- **Another source** is one transaction: mark every counted expense (`TransactionService.markAllNoLongerReported`, the same mark a delivery sets), then delete the
  `private_expenses_state` row. Without the row `window()` asks from 1 January of last year and the `as_of` check compares with nothing, so a new source whose answer is
  older is applied, not recorded as `older_note`. Fetch rows keep their old stamp and stay marked. It has a confirm page because one click takes every private expense
  out of the figures and there is no undo button.
- **Coming back** uses the existing restore path of `deliverFromBookkeeping`: with every old row already marked, the first fetch of the new source has `wouldRemove`
  = 0 and the guard lets it through; an id it lists brings that expense back with its category and note.
- **Claim.** `claimUnmarked()` stamps the unstamped state and fetch rows with the current fingerprint: on `ApplicationReadyEvent` (a listener, no thread of its own)
  and after a restore or an undo in `SettingsController`. Without an address it does nothing; a failure is logged with the class name only.
- **Not exported, not in a notification, never logged**: the fingerprint and the address.

## Assumptions

- **Question 3 of the issue (a source mark in the identity of `transactions`) is not built.** The owner's answer says an expense comes back if the new source lists
  the same id, which is the opposite of a source-specific identity. So an unrelated expense of the new source that reuses an old id gets the old row's category and
  note back. Follow-up #684 if the owner wants that closed (a migration on `transactions`, risk:high).
- After *another source* no fetch starts by itself (#685).
- The count in the notice covers counted expenses only.
- The migration is `V63`. If another open pull request merges a `V63` first, the later one takes the next free number (Flyway runs with `outOfOrder` off).

## What stays as it was

`docs/contracts/private-expenses-source.md`, the transactions CSV, the data export, the backup format (an older backup restores; its answer is claimed by the
current address), migrations up to `V62`, the configuration property names, `TransactionService.deliverFromBookkeeping`.
