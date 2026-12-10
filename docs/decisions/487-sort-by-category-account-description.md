# #487 Sort the transactions table by category, account or description

Part of the M8 bundle #639. Left out of #397 (`397-sort-transactions-table.md`), whose rules all still hold: `sort`/`order` query
parameters, the default left out of addresses, an unknown value falls back to the default, every order ends with the newest booking date and
the highest id, the export and the totals ignore the sort.

## Decisions

- **Three more columns:** `description`, `category`, `account` (codes in `TransactionSort.Column`). The first choice of each is A to Z; date and
  amount keep newest first and largest first.
- **Description** is what the page shows: the clean description, else the delivered one. A row without one comes last in both directions, like a
  row without a counterparty.
- **Account** is the account name without case, then the account id, so two accounts that share a name stay grouped.
- **Category** is the name the page shows for the row, worked out in SQL the way `CategoryService.assignments` decides it: a hand choice, else the
  rule's category unless the owner chose "no category" by hand. In three tiers that never swap with the direction: rows with a named category
  (by name, without case, in the chosen direction), then split rows (the page shows only the word *Split*, so they sit together), then transfers
  and rows without a category. Putting the unnamed tiers last in both directions is what the counterparty sort already does.
- **No index, no migration.** Like the counterparty and amount orders these use a temporary B-tree; the category order adds three correlated
  lookups per row, evaluated for every row that matches the filters (the page is the sorted top of that set).
- **Headers.** The same one copy of the header row (#397); the account header exists only where the table has an account column, so the
  transactions page shows six sortable headers and a table without sort (the account page, until #488) still shows plain ones.

## Assertions

No existing assertion was changed.
