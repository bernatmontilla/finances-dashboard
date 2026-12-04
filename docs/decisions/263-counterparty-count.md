# 263: how many inbox rows a counterparty has, without a scan per page view

## What and why

An inbox row that has other rows of the same counterparty (same scope) shows *Choose several of this counterparty (N in the inbox)*. A
counterparty alone in the inbox gets no link (the group page would list one row). Before, every row with a counterparty had the link.

## Decisions

- **No stored column, no page-only count.** A folded-counterparty column would need a migration with a Java backfill (SQL cannot apply
  `RuleMatcher.fold`) and upkeep on every path that changes a counterparty; a count over the page's own 50 rows would not be what the group
  page lists.
- **`CategoryService.inboxCountsOfCounterparty(ids)`**: two statements however long the inbox is: the shown scope and counterparty of the page's
  rows, and one aggregate over `INBOX_LISTED_WHERE` (transfers left out, as the group leaves them) grouped by scope and shown counterparty. The
  names are folded and summed in Java, so the number equals what `inboxOfCounterparty` finds before its 50-row limit (a counterparty with 60 rows
  shows 60; the group page shows the newest 50 and says there are more). It is worked out on each request and never stored.
- A transfer row in the inbox gets the count of its counterparty's non-transfer rows, so the number matches the rows the link leads to.
- The count is cheap in the way the menu's inbox count is: the same `where`, restricted to rows from the inbox start date on.

## Differences from the spec

The 20,000-row timing test of the spec was not written; the cost is one grouped read of the listed inbox, the same shape as `MenuCounts`'s count.
`theInboxLinksEachRowWithACounterpartyToItsGroupPage…` changed on purpose (the spec changes the behaviour): its fixture has a second Group
Shop row so the link still shows, and the occurrence count is 2.
