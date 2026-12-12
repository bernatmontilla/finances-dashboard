# 598: The reserved amount on the Business available history

The history of #276 stored `reserved_cents` every day but drew one line. It now draws the reserved amount as a second, dashed line on the same
scale (the owner's issue offered a dashed line or a column; the line also puts the amount in the Details table as a column).

## Changes

- `LineChart.AVAILABLE_RESERVED`: a second-line kind of its own, so the words are right. The caption says "Solid line: Business available. Dashed
  line: the amount reserved that day, already taken off it." (`chart.availableReservedNote`); the gross balance chart of #277 keeps "gross
  balance" (`chart.reservedNote`). The table column and the readout reuse "Reserved" (`chart.details.reserved`, `chart.point.reserved`).
- `LineChart.ofAvailableAndReserved` and `DailyHistory.reservedSeries`: no calculation, the stored `reserved_cents` as it is. A stale day is left
  out of both lines, so they break at the same days; a day without a row is a break in both (limit of one day).
- One scale for both lines (as the gross chart): when little is reserved, the line of Business available looks flatter than before, and the
  caption's lowest and highest now include the reserved amounts. This changes two assertions of `HeadlinePagesTest` (`lowest €0.00` instead of
  `€10,000.00`, and the paths are counted by kind) because the spec adds the second line (hard rule 3).
- Not drawn for Private free to spend (#601): that chart stays one line.

## Left out

The same second line for Private free to spend: filed as a new issue, no label.
- Superseded in part by #705: the caption's lowest and highest now come from the solid line only (`705-history-caption-solid-line.md`).
