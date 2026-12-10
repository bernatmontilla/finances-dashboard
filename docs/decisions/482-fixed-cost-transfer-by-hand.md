# 482: a fixed cost marked by hand as a transfer to an own account

Planning round 6 (`plan-round-6.md`, row #482) chose **by hand only**: nothing is guessed from a name.

- **Storage.** `fixed_cost.transfer_by_hand` (migration V63, `integer not null default 0`, 0 or 1). The migration marks no row. Only the
  owner's form writes it; sync, import, matching, proposals, restore and migration never do (hard rule 10). It travels in the backup, which is
  the database file.
- **One question decides.** `FixedCostService.transferCosts()` = the IBAN rule of decision 422 (unchanged, now `transferCostsByIban()`) **or**
  the mark. `committed()` and the forecast's budget spread follow without a change.
- **The mark only adds.** It cannot say "not a transfer" against an own IBAN; the owner changes the IBAN for that. The form says so in one line
  when the IBAN alone already makes the cost a transfer, so an unchecked box is not misleading.
- **Forecast.** The forecast learns only that the cost is a transfer, not which account receives the money. So `transfersWithin` (#453),
  `TRANSFER_IN` (#480) and the *left out* line (#481) stay IBAN-only; a marked cost keeps its full `FIXED_COST` event, as one to an own IBAN
  outside the counted accounts does.
- **Writers.** The old `create(...)` overloads store `false`; the old `update(...)` overloads keep the stored value (as they keep the category),
  so proposals, debt links and tick paths are unchanged. The mark changing alone is not a change of terms: matching links stay.
- **The category stays stored** on a marked cost (hard rule 10); it is just not committed.
- **Form.** A checkbox `transfer=yes`, shown for both scopes (the form has no script and the scope can change on it). An unchecked box sends
  nothing, so a save without it clears the mark.
- **Data export (hard rule 4).** `fixed_costs.csv` gets one new last column `transfer_by_hand` (`yes`/`no`); every earlier column keeps its
  place. `DataExportTest` pinned the exact column list, so that assertion gains the new column: the spec changes that behaviour.
- **Left out:** by-name recognition (#660), deriving the mark from matched transactions (#661), a mark on the list rows (#662), choosing the
  receiving account (#663), the demo data (#664).
