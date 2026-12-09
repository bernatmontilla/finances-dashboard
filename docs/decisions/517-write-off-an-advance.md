# 517: write off an advance

Part of the M8 bundle #641 (follow-up of #156).

## What was decided

- **A table of its own, `advance_write_off` (V58)**, one row per written-off advance, written only by `AdvanceService` and only by the owner's own action
  (hard rule 10). The row holds the category, **the amount that was open when it was written off** (more than zero) and the time. Removing the row is
  the undo. Nothing existing was changed by the migration.
- **The amount is stored, not worked out when read.** A repayment can no longer be linked once an advance is written off (`Reason.WRITTEN_OFF`), so
  the open rest does not move, and what is counted as spending is exactly what the owner wrote off. If the row of a repayment that was linked before
  becomes a transfer later, the stored amount is not changed; undo and write off again to take the new rest.
- **Counted as spending**: `SpendingService` has a fourth `union all` branch (`advance_write_off` joined to its advance and the advance's transaction),
  with the same `counted` where as the other branches. So it counts in the **booking month of the advance**, in the chosen category, only while the
  advance's own transaction is booked, not a transfer, still reported and on a private account. Budgets, reviews, runway and forecast follow
  through `SpendingService`, as for any spending. The transactions list does not show it (it is not a transaction row); the transaction of the
  advance shows *Written off* on the advance's line.
- **Who can be written off, and into what**: an advance that is open (listed, something owed). The category must exist, not be archived and apply to
  private spending (`scope` private or both): `Reason.CATEGORY_INVALID`. The form lists exactly those categories.
- **Locked like a settlement**: the split of a transaction with a written-off advance cannot be changed or removed (`ADVANCE_WRITTEN_OFF`; the same
  guard point `checkNotSettled`), a scope-change clear keeps the split (`clearPlan`), and the category cannot be deleted while a write-off stands on it
  (it is counted in `usage.bySplit` and in the delete statement). Archiving a category is allowed: the write-off keeps counting.
- **Undo** is `POST /advances/{id}/write-off/remove`, nothing happens for an advance that is not written off.
- **Page**: each open advance has *Write off* next to *Link money that came back*; a folded list *Written off (N)* holds the written-off ones with their
  category, month and amount and a *Take back* button. The total owed and *Per person* leave them out; the *Paid back in full* list does too.
- **Export** (hard rule 4): five new columns at the end of `advances.csv` (`write_off_category_id`, `write_off_category`, `write_off_amount`,
  `write_off_amount_cents`, `written_off_at`), empty when not written off. The contract stays at version 1; the first eight columns are unchanged.
  `DataExportTest` states the new header (an existing assertion that changes because the spec adds the columns, not a loosened one).
- **Logging**: counts only (`Wrote off an advance`, `Took back a write-off of an advance`).

## Left out

Writing off part of an open rest (the whole open rest is written off); a reason or note for the write-off.
