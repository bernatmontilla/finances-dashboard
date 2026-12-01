# 214: category choices and review skips in the data export

Follow-up of #163 and #213. Two files are added at the end of the export zip: `category_choices.csv`
(`transaction_category`, V15) and `review_skips.csv` (`transaction_review_skip`, V16).

- **Stored rows, as stored.** One row per row of the table, ordered by `transaction_id`. No column for
  the rule category (derived data, filed apart as #251), for whether a choice still shows (a split or a
  transfer hides it in `transactions.csv`) or for whether the row is still in the inbox.
- **Names.** Like the other owner-decision files (`income_choices.csv`, `transfer_choices.csv`).
  `category` is the category's name from the same map as `budgets.csv` and `split_parts.csv`, so an
  archived category keeps its name.
- **Reads** go through `CategoryService.storedChoices()` and `storedSkips()`, whole tables in one query
  each, like #213: both hold only what the owner did one row at a time. No SQL in `finances.backup`.
- **Contract:** backwards-compatible. Files are added at the end, version 1 stays, the first
  twenty-five entries keep name, columns and order. The "twenty-five entries" tests in
  `DataExportTest` and `SettingsBackupPagesTest` now list twenty-seven with the same first twenty-five;
  the spec changes that behaviour.
- **Environment note:** the local machine had only JDK 21, so the build ran with
  `-Dmaven.compiler.release=21`; CI compiles with JDK 25.
