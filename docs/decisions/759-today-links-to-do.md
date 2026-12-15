# 759: Today's transfers and income needs lead to the To do tabs

Issue #759, following #743 (answer in To do), #748 (income proposals page).

- `TodayViews.transfers` and `TodayViews.income` link to `/review/transfers` and `/review/income`.
  The card button and the line of links share one href in `queue(...)`, so both change together.
- Only the destination changes: ids, message keys, counts, kinds and order are as before. The counts
  already equal the tab counts.
- `/transfers/proposals` and `/income/proposals` stay (rejected pairs, hidden proposals, *Propose
  again*, *Undo*); the tabs link to them and so do the other pages that did before.
- The fixed costs need stays on `/fixed-costs` until fixed-cost proposals can be answered on the tab
  (#758, #810); the splits need has no tab (#811).
- The assertions on the old hrefs in `TodayViewsTest`, `OverviewPagesTest`, `IncomePagesTest` and `TransfersPagesTest`
  changed because the spec changes that behaviour (hard rule 3).
