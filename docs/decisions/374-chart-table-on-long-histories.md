# 374: a shorter Details table on long histories

- Of the two ways the issue names (one row per month beyond a year, or paging), one row per month: paging needs
  state or the script, and the table is a fold that works without either.
- The last 366 days keep a row for every change. Before them the server writes one row per month: the value that
  stood on the first day of the month (or of the history, for the first one), plus every break row, so a break never
  turns into a value (it stays "no current balance"). Two years of daily changes go from about 730 rows to about 380.
- It is thinned only when that makes the table shorter: a long line that never changes keeps its one row.
- The rows also feed the readout and the cursor line (#306, #370). For a day before the cut they therefore show the
  row of the month, named by its own date, never a value for another day; the fold says so in one line with the day
  the thinning starts (`chart.details.thinned`). The line itself is still drawn from the full series.
- The rule is in `LineChart.points` and is unit tested without the web layer (`LineChartTest`); the note and the
  row count are checked on a real page (`WealthPagesTest`).
