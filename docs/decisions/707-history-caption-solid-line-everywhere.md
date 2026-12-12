# #707: one rule for every history chart, the caption describes the solid line

The owner decided (planning round 8, on the issue) that on every history chart the caption's *lowest* and *highest* describe the solid
line, and a dashed line is context, as #705 did for Business available and Private free to spend. Charts without a dashed line do not change.

- `LineChart.of(...)`: whenever a second (dashed) line is drawn, the caption's two figures are the extremes of the solid line's steps. This
  now also covers the gross balance chart with its reserved line (#277) and the account and wealth charts with the amount put in (#124).
  The test is "is there a second line", not the kind of chart, so a later chart with a dashed line follows the rule without a new branch.
- The scale is unchanged: paths, dashed paths, the zero line and the mark are worked out over both lines as before, so the dashed line stays
  on the same scale and the table's *Reserved* / *Put in* column stays. No new record field, no new message key.
- Not changed: the numbers chart (runway), the after-tax, balance (without a put-in line), net worth and forecast charts: they draw one line.
- Spec change to existing assertions (hard rule 3): `LineChartTest.aSecondLineIsDrawnOnTheSameScaleAndItsExtremesCountForTheScale` (`highest €400.00`,
  the put-in amount, is now `€200.00`), `theGrossAndReservedAndPutInCaptionsKeepTheExtremesOfEveryLine` (renamed, `lowest €200.00` is now
  `€9,000.00`), and `HeadlinePagesTest.theBusinessBuildUpChartsTheGrossBalanceAndWhatWasHeldBackOverTime` (`lowest €5,000.00` is now `€15,000.00`).
  The account and wealth page tests did not need a change.
