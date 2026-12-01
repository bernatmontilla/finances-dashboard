# 213: export income, budget, transfer and split tables

Follow-up of #163 and #212: `docs/contracts/data-export-csv.md` (still version 1) gets eight files at
the end of the zip: `income_sources.csv`, `income_expected.csv`, `income_choices.csv`, `budgets.csv`,
`transfer_choices.csv`, `transfer_rejections.csv`, `splits.csv` and `split_parts.csv`. The seventeen
files before them keep their names, columns and order.

- **One file per table.** `transfer_rejection` (V23) is included with the transfer choices: it is the
  owner's decision about transfers too (hard rule 10).
- **Stored rows only, nothing worked out.** No received income, no budget spent or left, no split
  "needs review" flag, no derived `is_transfer`/`transfer_with` (`transactions.csv` has `transfer`).
  A removed budget (null limit) and an "income of no source" choice are exported as they are stored,
  with the limit or the source empty.
- **`splits.csv` `amount`** is the amount the split was made for, as stored; the reader compares it
  with `transactions.csv` to see that the bank changed the amount.
- **`currency` columns** on `income_expected.csv` and `splits.csv`, which have none in the database:
  the contract puts `EUR` next to every amount.
- **`split_parts.csv` is ordered by transaction then position, not by `id`**: editing a split keeps
  part ids by position, so id order is not the owner's order. The contract names the exception.
- **`income_sources.csv` is ordered by `id`**: `IncomeService.sources()` returns them by name, so
  `DataExport` sorts them, as it does the categories.
- **Reads go through the owning services**, one query per table, new small records for the rows
  (`IncomeService.storedExpected/storedChoices`, `TransferService.storedChoices/storedRejections`,
  `BudgetService.storedBudgets` over `BudgetRows.all`, `CategoryService.storedSplits/storedSplitParts`).
  No SQL in `finances.backup`. No shared snapshot (#217).
- **Formula guard:** names, `kind`, `rhythm`, `choice`, counterparty, IBAN, `category`, `source` and
  `note` are text and guarded; ids, `position`, months, dates, moments, amounts and cents are not.
  A note with a line break is one quoted field.
- **Left out:** the private-expenses fetch log and state (V21, #232), derived figures (#233).
- **Changed assertions (hard rule 3):** the "exactly these seventeen entries" lists in
  `DataExportTest` and `SettingsBackupPagesTest` are the twenty-five entries now, the first seventeen
  unchanged, and the header-only test covers the eight new files. The spec changes that behaviour.
- Branch: the cloud session was given the branch `claude/awesome-allen-55wepz` instead of
  `claude/213-...`; the PR says `Fixes #213`.
