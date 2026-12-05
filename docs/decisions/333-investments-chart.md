# 333: chart of investment gain and put in over time

- The chart draws two lines on one scale, as the account page already does for one account: the **value** of all investment accounts
  together (private and business, active only) and the **amount put in** (all their deposits and withdrawals added up). The gap
  between the lines is the gain or loss; the chart works out no gain figure of its own, so it cannot disagree with the total above it.
- The value line is `NetWorth.overTime` over those accounts: a day on which one of them has no current value is a break, never zero,
  and the page says on which day the line stops when that is before today. The put-in line is a step line from the first deposit to
  today and never goes stale (it is the owner's own record), as on the account page. Without at least two days of values there is no
  chart, and the put-in line alone is never drawn.
- The chart sits in the investments section, under the figures; its values are in *Details* as a table, as for every chart.
