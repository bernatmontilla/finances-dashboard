# #705: the history caption's lowest and highest come from the solid line

On the *Business available* (#598) and *Private free to spend* (#666) histories the caption's *lowest* and *highest* were taken over
both lines, so *lowest* was often the smallest reserved amount (for example `€0.00` when nothing was reserved), not the lowest figure the
chart is about. The owner decided on the issue (2026-12-12) that they come from the solid line only. This changes the caption choice of
#598 and #666.

- `LineChart.of(...)`: for the kinds `AVAILABLE_RESERVED` and `PRIVATE_FREE_RESERVED` the caption's two figures are the extremes of the solid
  line's steps (every step, not the thinned table rows of #374). The scale is unchanged: paths, dashed paths, the zero line and the mark are
  worked out over both lines as before, so the dashed line stays on the same scale and the "Reserved" column of the folded table stays.
- Unchanged on purpose: the gross balance chart with its reserved line (#277), the put-in charts (#124), the numbers chart and the forecast
  chart keep extremes over every line they draw. Whether they should change is filed as #707.
- No new record field, no new message key; the caption words are as they were.
- Spec change to existing assertions (hard rule 3): `LineChartTest.theAvailableAndReservedChartDrawsTheReservedAmountAsTheSecondLine…`
  (`lowest €200.00` is now `€9,000.00`); in `HeadlinePagesTest`: `severalRecordedDaysAreChartedWithABreak…` (`lowest €0.00` is now
  `€10,000.00`), `aStaleDayIsABreakAndTheLineEndsOnTheNewestDayThatWasNotStale` (`lowest €0.00` is now `€10,000.00`),
  `theBusinessAvailableChartDrawsTheReservedAmountAsADashedLine…` (`lowest €200.00, highest €10,100.00` is now `lowest €9,900.00, highest €10,100.00`),
  `onePrivateDayGivesTheNotEnoughSentence…` (`lowest €0.00` is now `€1,200.00`) and
  `thePrivateHistoryChartDrawsTheReservedAmountAsADashedLine…` (`lowest €200.00` is now `€1,100.00`).
