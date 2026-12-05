# #262 Choose several rows at once on /transactions

Part of the M7 bundle #548. Left out of #147 (which does it for the review inbox, one counterparty).

- **A mode of the page, not a filter.** `/transactions?select=1` (the link *Choose several rows*)
  adds a box to every row, one category choice and one button below the table, inside one POST form
  to `/transactions/categorise`. It works without the script. The mode is left by every link that
  changes the list (pager, sort, filters); the ticks are per page by design, like the review inbox.
  After a save the page goes back to the same list (filters, order and page kept) with a line
  saying how many rows were set.
- **What it writes.** `CategoryService.setHandForRows`: a hand choice on each ticked row, the three
  writes of `setHand` (the choice, no review-skip mark, no "no category" mark), in one database
  transaction, no rule added or run. Unlike #147 the rows may have a rule category or an earlier
  hand choice: that is the point of this page (fixing a wrong category), and it is what `setHand`
  does for one row. It is the owner's own action; no sync, import or migration is involved (rule 10).
- **Refusals store nothing**, all checked first: no row ticked or more than one page
  (`TransactionService.PAGE_SIZE`), unknown row or category, archived category, a transfer between
  own accounts, a category that does not fit the account scope of any ticked row. The page shows the
  reason and keeps the ticks. A transfer row has a disabled box. A split row can be ticked: the hand
  choice is stored as for one row, the split keeps deciding the category (as on the transaction page).
- Left out: "tick all", and carrying the mode through the pager.
