# 528: income proposals and rejections in the data export zip

Left out of #167. Round 6 (`docs/decisions/plan-round-6.md`): new files at the end of the export only.

- Three files after `income_pauses.csv`: `income_proposals.csv`, `income_proposal_charges.csv`, `income_rejections.csv` (entries 47 to 49; the first 46 are
  unchanged, the contract stays at version 1). Read inside the one snapshot of #217, through `IncomeProposalService` (`storedProposals`, `storedCharges`,
  `rejections`), never raw SQL in `finances.backup`.
- Same shape as the fixed cost files (#212): every stored proposal, also one that an income source or a rejection hides now; ordered by `id`; the
  charges by `proposal_id` then `transaction_id`. `StoredProposalCharge` is shared with the fixed cost files (the same two ids).
- No `scope` column: income is private only (V46). No `name_key`: it is derived from the name and the IBAN and the reader has both.
- The rejections are the owner's data (hard rule 10) and M7 promises a complete export; the backup already held them.
- Four tests that pin the position "Nth to last" and the length of the zip move by three, as `docs/gotchas.md` says a new file does.
