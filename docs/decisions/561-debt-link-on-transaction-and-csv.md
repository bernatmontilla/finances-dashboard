# #561 Show a transaction's debt link on the transaction page and in the transactions CSV

Part of the M8 bundle #639. Left out of #287 (`287-debt-links.md`): the owner confirms a payment on the debt's page, and the transaction itself said
nothing about it.

## Decisions

- **What counts as a link** is what the calculation counts: a row in `debt_link` (confirmed by the owner) whose transaction is still spending
  (`amount_cents < 0`), as `DebtService.links` reads them. A suggestion nobody confirmed and a dismissed one are not links and show nothing.
  `DebtService.debtsOf(ids)` is the one reader: one query for a page of ids, reads only.
- **The transaction page** lists *Confirmed as a payment on the debt <name>* among the links of the transaction (next to reservations and fixed
  costs), as a link to the debt's page. Unlinking stays where it was, on the debt's page.
- **The CSV** (`docs/contracts/transactions-csv.md`, and so `transactions.csv` of the data export zip) gets one column, `debt`, **at the end**: the
  debt account's name, empty for every row that is not linked. It is a text column (formula guard); no existing column is renamed, reordered or
  changed (hard rule 4). An older file without the column has none linked. The account's name is already in the file as `account`, so nothing new
  about the owner's setup leaves the machine that was not in it.
- **No migration, no new table**; nothing is written (hard rule 10).

## Assertions

The two assertions that pin the exact header and the exact list of columns of the transactions file (`TransactionExportTest`) now end with `debt`:
that is the change the spec asks for. Nothing else was changed.
