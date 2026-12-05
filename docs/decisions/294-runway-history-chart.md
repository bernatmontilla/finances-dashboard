# 294: runway history as a chart

- The twelve month-ends of the table are also drawn as one line, oldest first, in months with one decimal (the same rounding down as
  the figure). The table stays, folded behind *Details* with the table of the chart's own values.
- A month-end without a figure (savings not known then, no spending to divide by, too large) breaks the line: never zero. With
  fewer than two month-ends that have a figure there is no chart and the page says what it needs.
- `LineChart` got `ofNumbers(segments, format)`: the same drawing for plain numbers, where the caller says how a value is written.
  The unit (months) is said by the page text, so no text of the interface is built in Java.
