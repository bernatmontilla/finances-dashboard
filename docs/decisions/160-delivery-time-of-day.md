# #160 Time of day for transactions deliveries

Part of the M7 bundle #548. Left out of #110.

- `DeliveryView` carries the time of day of the delivery (`time`, "07:10" in the installation's zone,
  `BankViews.time`) for today and yesterday, and its age phrase is the one a balance with a bank
  timestamp already uses: `age.todayAt` "(today 07:10)" and `age.yesterdayAt`. No new wording.
  An older delivery counts days as before ("(3 days ago)"), the short badge ("today", "yesterday",
  "3 d") is unchanged. Everything that shows a delivery (accounts list, the pages that name what
  their figures rest on) gets it, because they share `AccountViews.delivery`.
- The day is still the day in the installation's zone, so a delivery at 23:30 UTC is "today 00:30"
  for a zone ahead of UTC.
- Existing assertions changed on purpose (the spec changes that behaviour, hard rule 3):
  `AccountViewsTest` (the keys of a delivery of today and yesterday, its age argument) and three page
  assertions that expected `(today)` after "Transactions delivered": they expect `(today HH:mm)`.
