# 396: the account page's transaction list as the table of #308

Markup and CSS only; no route, query, calculation, migration or message changed.

- **One fragment.** The account page now renders `fragments :: transactionsTable(view, labelledBy, showAccount)`, the one that `/transactions` uses; the older
  `fragments :: transactions` (the `<ul class="list transactions">`) is gone, nothing else used it (the review pages have their own markup).
  `/transactions` passes `showAccount = true`.
- **No account column on the account page.** Every row is of that account, so the column is left out (five columns) and the table has the extra class
  `no-account`; below 64rem the date then takes the whole second line (one CSS rule). The row's other content, the pending and *no longer reported* marks, the
  category dot with its name, the transfer and split labels, the note, the long-description fold and the as-delivered fold are those of #308.
- **Label.** The table is labelled by the *Transactions* heading of the page (`account-transactions-heading`), as `/transactions` is by its own.
- **No sort headers.** The account page's view has no sort, so it shows the plain header row; sorting an account's list is not part of this issue.
- **Assertions changed (hard rule 3, the spec changes this markup):** `RowLayoutPagesTest` (the account page's list is a `<tr>` row: `anAccountPagesTransactionRowIsATableRowWithTheAmountInItsOwnCell`;
  the "name before the date" assertion is gone because the date is the first column) and `TransactionsPagesTest.anIncomingRowIsMarkedAndKeepsItsFigureAndAnOutgoingOneKeepsItsMinus`
  (`<li class="incoming">` became `<tr role="row" class="incoming">`). The amounts, marks and counts asserted are unchanged.
