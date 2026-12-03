# 312: budgets and forecast in the new style, with a forecast chart

The Budgets (`/budgets`) and Forecast (`/forecast`) pages follow *Look and use*: number first, details on tap, colour never alone. The
forecast gets a line chart (this covers #211). No figure changes, no route, form field, stored row, migration, dependency or script.

- **Budget row**: name, one state word, a bar, then "spent of limit", the percentage and what is left. The bar is the markup of the
  overview card (decision 307): an `aria-hidden` inline `<svg class="budget-bar">` with a `<rect width="N%">`, `N = RowView.bar()`
  (capped at 100). The fill is the category colour (`cat-N` from `CategoryColour.cssClass(id)`, decision 302, set on the row so `--cat`
  reaches the fill); the state colour moved to the word. The overview card keeps its own fill (#417 asks for the category colour there).
- **Month mark**: `BudgetProgress.monthElapsedPercent(month, today)` is `floor(day * 100 / length of month)` for the current month and -1 for any
  other (no line). It is the same share the pace rule uses, only a picture. Drawn as a `<line class="month-mark">`; a `?` help explains it.
- **One word**: over and near as before; otherwise *Spending faster than the month goes* when pace is ahead (calling it *on track* would
  contradict `BudgetProgress`), else the new *On track*. A past month keeps *Within the limit* / *Over the limit this month*. The separate pace
  sentence *On track for this day of the month* is no longer shown (the key `budgets.pace.on_track` stays unused; no test asserted it).
  `RowView.stateKey`/`paceKey` keep their meaning for the overview and the monthly review; the page reads the new `wordKey`/`wordClass`.
- **Folded forms**: the change form and *Remove budget* sit in `<details class="details budget-change">` per row; the add form in one
  `<details>` that opens when a typed category or amount comes back (an error is never hidden). The hint *A change applies from this month on*
  and the page intro are behind `?` helps (the hint once, beside the list heading). Every action, field name and id is unchanged.
- **Forecast series**: `Forecast.Result` also carries `days` (the end-of-day balance of every day, empty on `TOO_LARGE`) and `segment()`: a
  zero-width first step holding the start balance, then one step per run of equal balances, each ending on the day the next starts (as
  `BalanceSeries.of`). So the chart's lowest value is always `lowest()`, even when the start balance is the lowest.
- **Mark on a chart**: `LineChart.Mark(x, y, date, amount, negative)` on the chart's own scale (`y(...)`), nullable; `LineChart.of(segments, owed,
  markDay, markCents)`. Without a mark every existing chart renders as before (account, wealth, after-tax). With one the fragment draws a
  dashed vertical `chart-mark` line (`--over` below zero) and a caption naming the lowest amount and day; the gap note is left out (a forecast
  has no breaks). The shape is a help, the words carry the meaning.
- **Forecast page order**: lowest figure (the existing sentence, now large, the warning word beside it), the age line, the chart, the start
  line (muted), the periods, the assumptions behind *Details* (`#forecast-assumed` stays). The intro is behind a `?` next to the heading.
- **Assumption**: the chart covers today to the end of the last period (decision 122's horizon, the end of the third month after this one).
- **Left out**: committed fixed costs as a second bar segment (#416), category colours on the overview card (#417), a cursor line (#370) and a
  shorter details table (#374).
- Both pages: no `style=`, no inline script, nothing from another host; hover values come from the existing `app.js` through `data-x`/`data-label`.
