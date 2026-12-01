# 42: the after-tax history chart

The build-up page of Business available (`/build-up/business`) draws the after-tax available amount over time, from the values #18
stores (`after_tax_value`). It reuses the chart of #123 (`BalanceSeries`, `LineChart`, `fragments :: lineChart`) unchanged.

## One value per day

`AfterTaxService.days` (pure, package-private) takes the whole history and keeps, for each local day of the zone given
(`accounts.zone()`), the value with the latest `as_of` instant; two values with the same instant: the higher id. This is
`AfterTaxStore.current()` applied per day, so the newest day always shows the headline's value. Instants are compared, never text.
The order in which values were received plays no part: an answer received later with an older `as_of` (`older_than_known`) lands on
its own day. The amount is `available_cents` as the source sent it, mismatch or not; nothing is calculated from gross or reserved.

## Gaps

`AfterTaxService.limitDays()` is the after-tax freshness limit in hours rounded up to whole days, at least 1 (2 with the default 48 h).
A stretch longer than that is a break in the line, never a zero. The hour-level difference stays in the stale mark beside the headline.
When the headline marks the newest value stale (older than the limit in hours, or the newest fetch failed), the line is not carried on to
today: it ends on that value's own day, so the chart never shows as current what the headline marks as stale (found in review).

## Where

Only for the business slug and only when the page already shows the after-tax value (`page.hasAfterTax()`). With fewer than two days
the page says so (`buildup.afterTax.chart.notEnough`) and draws nothing; without a source or a value, nothing about the chart appears.
A GET only reads the stored history and never calls the source. The shared gap note is kept as it is.

## Assumptions

- The chart sits on the build-up page, not on the settings page.
- The whole stored history is drawn, with no range picker; it grows by about one row per day. Pruning is #44. A change of source URL
  mixes two sources in one line until #45 handles it.
- A mismatched value is charted at its `available_cents`; the warning above it already says the source's numbers do not add up.

## Left out

Zoom or range (#275), Business available over time (#276), gross and reserved lines over time (#277), a table of received values (#278).
