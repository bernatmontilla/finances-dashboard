# #488 Sort the account page table (and why the review inbox is left out)

Part of the M8 bundle #639. Left out of #397 (`397-sort-transactions-table.md`).

## Decisions

- **The account page (`/accounts/{id}`) takes `sort` and `order`** exactly as `/transactions` does (`TransactionSort.parse`, an unknown value is the
  default, the default is left out of addresses, any change of order goes to page 0). The table uses the same sortable headers; there is no account
  column on this page, so the account order is not offered. `TransactionService.forAccount(accountId, sort, page)` is new; the old signature uses the
  default order.
- **Rows keep no list to go back to.** On `/transactions` a row link carries `?back=` (#137); the account page never did, and still does not: the
  page has no filters, and the transaction page's *back to the list* leads to `/transactions`. `TransactionViews.accountPage` gives sortable headers
  without that.
- **No export here.** The account page has none.

## The review inbox: left out

The inbox is a list of cards with one category choice each, not a table with columns, so there is no header to click. An order there needs a
design choice (a row of order links above the list? only date and amount?) and every inbox action (a choice, *leave uncategorised*, a remembered
rule, *choose several*, *accept all*) redirects to `?page=N` and would have to carry the order, or the page just worked on is a different one.
That is filed as #670 for the lead, without labels.

## Assertions

No existing assertion was changed.
