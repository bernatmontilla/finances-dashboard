# #677: categorised or split incoming rows are no income proposal

Part of the M9 bundle #694. Left out of #530 (`530-irregular-income-proposals.md`). The owner's answer is on the issue (planning round 7,
`plan-round-7.md`): yes, only proposals change; a confirmed income source stays as it is.

## Decisions

- **Rule 1 of #120 applies to detection.** An incoming private row with a split or a category (the owner's choice, else a rule's) counts for no
  source: it is a refund of that category, not income. Detection (`IncomeProposalService.read`) now leaves such a row out, the same way it
  already leaves out a row with an `income_choice`. The test is `IncomeService.CATEGORISED`, made package-private for this: one SQL expression
  for "this row has a category or a split", not a copy.
- **Both kinds change.** The rows are read before `RepeatingCharges` and `IrregularIncome` look at them, so a repeating and an irregular
  proposal stop counting such rows alike. A row that leaves a run may leave too few payments, and the proposal is then not found at all.
- **A proposal already shown disappears at the next detection, it is not rejected.** `store()` already deletes a stored proposal that is no longer
  found, and a rejection is written only by the owner's *Not an income source*, so `income_rejection` is untouched. Like a removed source
  (`167-income-proposals.md`), this happens at the next sync, import, start-up or undo of a rejection, not the moment a row is categorised.
- **Nothing else changes.** A payer that has an income source is still never proposed (`blocked()`), and `IncomeService.month` is not touched:
  rows a confirmed source counts keep counting as income whatever their category or split (rule 1: counted for a source, it is income).

## Assertions

No existing assertion was changed.
