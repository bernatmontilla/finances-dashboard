# 267: the balance list of an account page for long daily histories

A linked bank account keeps one balance per day for good, so the list behind *Balance history* grew without end. Markup, one view helper and CSS; no route, query or
stored row changed.

- The list shows the newest 30 balances (`AccountViews.RECENT_BALANCES`); the others are in a second table inside a nested `<details id="balance-history-older">`
  with its count (*Older balances (N)*), closed by default. Together the two tables hold every balance exactly once, with the same *Correct* link per row of an
  account entered by hand, so no row is lost and nothing needs a script or a new route.
- Why a fold and not pages: a page needs a route, a query and a pager for a list that is read rarely; the whole history is already loaded for the chart.
  A second table is the least code that keeps every row one tap away at phone width.
- One fragment (`fragments :: balanceHistoryTable`) renders both tables. An account with 30 balances or fewer shows no fold.
- The key figure, the chart and the stale rule read the full history as before: only the list is cut.
