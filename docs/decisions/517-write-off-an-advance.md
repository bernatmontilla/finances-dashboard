# 517: write off an advance

Part of bundle #641 (M8). Follow-up of #156.

## What was decided

- **A new table, `advance_writeoff` (V60)**: one row per written-off advance (advance, category, when). Only `AdvanceService` writes it, only from the
  owner's own form (*Write off*) and its undo; no delivery, sync, import, restore or migration does (hard rule 10). An older backup restores with it empty.
- **The amount is not stored.** What is written off is the open rest, worked out when read: the size minus the repayments whose incoming row still
  counts, never below 0 (the same rule as the open rest). So a partly repaid advance is written off for what was left, a repayment that stops counting
  later (its row becomes a transfer) raises it again, and nothing can drift from the repayments.
- **Where it counts**: `SpendingService` has a fourth `union all` branch (the third was the part without a category, #258): the written-off rest, negative
  like spending, in the chosen category, in the booking month of the advance's own transaction, only while that transaction counts (booked, not a
  transfer, still reported, private account). Budgets, the monthly review, the forecast and runway read `SpendingService`, so they follow without a change.
  The transactions list and its category filter do not show it: it is not a transaction row, and the Advances page and the transaction page of the advance
  say it is written off.
- **Which category**: not archived, scope private or both (`CATEGORY_INVALID` otherwise; the form lists those only).
- **After a write-off**: the advance has no open rest (it leaves the total owed, the per-person totals and the open list) and is listed in a folded
  *Written off (N)* with an *Undo write-off* button. Undo deletes the row; everything counts as before.
- **Linking a repayment to a written-off advance is refused** (`WRITTEN_OFF`, with nothing stored); the owner undoes the write-off first. **A split with a
  written-off advance is locked** like one with a settlement (`ADVANCE_SETTLED`, text widened), so an advance id never changes under a write-off.
- **A category in use**: a write-off counts as use (`Usage.bySplit`), so a category is not deleted while one stands on it, and a merge moves it.
- **Export** (hard rule 4): three new columns at the end of `advances.csv` (`written_off_at`, `written_off_category_id`, `written_off_category`); the
  contract stays at version 1 and `docs/contracts/data-export-csv.md` says so.
- **Logging**: `Wrote off an advance` and `Undid the write-off of an advance`; no name, amount or counterparty.

## Existing assertion changed (hard rule 3)

`DataExportTest` pinned the exact columns of `advances.csv`; the spec adds three at the end, so the list now ends with them.
