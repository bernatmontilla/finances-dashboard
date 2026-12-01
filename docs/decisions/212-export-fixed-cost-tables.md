# 212: export the other fixed-cost tables

Follow-up of #163: `docs/contracts/data-export-csv.md` (still version 1) gets eight files at the end of
the zip: `fixed_cost_paid.csv`, `fixed_cost_unpaid.csv`, `fixed_cost_skipped.csv`,
`fixed_cost_matches.csv`, `fixed_cost_prices_kept.csv`, `fixed_cost_proposals.csv`,
`fixed_cost_proposal_charges.csv` and `fixed_cost_rejections.csv`. The nine files before them keep
their names, columns and order: the contract forbids removing a file or changing a column, not adding
a file at the end.

- **One file per table**, so ticks, unticks and skips are three files, not one with a "type" column.
- **Every stored row, nothing worked out.** All stored proposals are exported, also those that a fixed
  cost or a rejection now hides (that is worked out on read), and all their charges. `group_key` and
  `name_key` are internal matching keys and are left out; a column can be added at the end later.
- **Rows without an `id`** are ordered by their key (fixed cost then month, fixed cost then
  transaction, proposal then transaction); rejections by `id` (the page lists them by name).
- **`month` is `yyyy-MM` as stored**, with the moments in UTC with `Z`. They are not formula-guarded,
  names are. A kept price whose stored amount is empty (a row from before the amount was kept) has both
  amount fields empty.
- **Reads go through the services** (`FixedCostService.ticks/unticks/skips/links/keptPrices`,
  `FixedCostProposalService.storedProposals/storedCharges`, existing `rejections`), one query per
  table, new small records for the rows. No raw SQL in `finances.backup`. No shared snapshot (#217).
- `DataExport.COLUMNS` is built with `Map.ofEntries` now (`Map.of` takes at most ten pairs).
- **Changed assertions (hard rule 3):** the "exactly these nine entries" lists in `DataExportTest`
  and `SettingsBackupPagesTest` are the seventeen entries now, the first nine unchanged, and the
  header-only test covers the eight new files. The spec changes that behaviour.
- Branch: the cloud session was given the branch `claude/awesome-allen-q69sc9` instead of
  `claude/212-...`; the PR says `Fixes #212`.
