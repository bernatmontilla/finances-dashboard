# #666: the reserved amount on the Private free to spend history

Same as #598 for the Business available history (`598-available-history-reserved.md`), with the private words.

- `LineChart.PRIVATE_FREE_RESERVED` and `ofPrivateFreeAndReserved`: a second-line kind of its own, so the caption says "Solid line: Private free
  to spend. Dashed line: the amount reserved that day, already taken off it." (`chart.privateFreeReservedNote`). The table column
  ("Reserved") and the readout reuse #598's words; nothing says "Business".
- `OverviewController.history` takes the way to draw the chart instead of a flag, since both histories now draw the reserved line. The
  reserved amounts are the stored `reserved_cents` as they are (`DailyHistory.reservedSeries`, shared): no calculation, a stale day is left
  out of both lines so they break at the same days.
- One scale for both lines, as for the business chart: the lowest and highest in the caption now include the reserved amounts.
- Spec change to an existing test (hard rule 3): `thePrivateHistoryChartStaysASingleLine` asserted the one-line chart that #601 shipped
  ("not drawn", `601-private-free-history.md`); it is replaced by the tests of the two lines, the stale break and the words.
- The same spec change touches `onePrivateDayGivesTheNotEnoughSentenceAndSeveralDaysAChartWithABreakAtAStaleDay`: its days store nothing
  reserved, so the caption's lowest is now `€0.00` (the dashed line is on the same scale) and the paths are counted by kind (`solidPaths`),
  as #598 did for the business tests.
- Superseded in part by #705: the caption's lowest and highest now come from the solid line only (`705-history-caption-solid-line.md`).
