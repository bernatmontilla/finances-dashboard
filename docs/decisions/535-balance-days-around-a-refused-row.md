# 535: the balance days around a refused row are stored

Part of bundle #642 (M8). The owner's answer (planning round 6, [plan-round-6.md](plan-round-6.md)): store every day except the one with
the refused row, and say which day was left out. **This changes decision [266](266-balance-per-csv-row.md)**, which stored no day at
all from a file with a refused row.

## What was decided

- A refused row whose **date could be read** (its amount, balance or reference was the problem, or its date is in the future) names its
  day. That day is left out of the balances; every other day is stored as before (the same end-of-day rules, the same "never over a
  typed balance"). A day is only named as left out when it holds a balance: a refused row with a balance cell, or other rows of that
  day that have one. A day with no balance at all was never a day of the history.
- The report and the preview name the days (`ImportReport.balanceDaysLeftOut`, `ParsedFile.balanceDaysLeftOut`, at most 200 shown),
  with message keys `import.report.balanceDaysLeftOut` and `import.balance.leftOutDays`.
- A refused row whose **date could not be read** (a date that does not exist, too few columns) gives no day to leave out, so it cannot
  be told which day is safe: **no day is stored**, as in 266, and the report says so (`balanceDaysUnplaced`, `import.balance.noDays`).
  This is the one case where the refused row still blocks every day, and it is the answer to "which day was left out" being unknown.
- The refused row's date counts for the order of the file (the newest-first / oldest-first reading that picks the last row of a day)
  and for which dates are the first and the last of the file (a day at the edge may be partial, #533). A refused row that goes against
  the order of the file therefore makes the order unknown, as an accepted row would.
- The result for the **newest** day is `NOT_DETERMINABLE` when a refused row is on that day or on a later one: the refused row may be the
  newest row of the file, so its balance is not known. The older days are stored anyway. A refused row on an older day does not change
  the newest balance.
- The rest of 266 is unchanged: on a debt one negative balance refuses the whole list; the same file again adds nothing; the stored days
  are marked imported (#533) and a removed one stays removed (#534).

## Spec changes to existing assertions (hard rule 3)

Two tests described "a refused row means no day is stored" and now describe the new rule:
`aRefusedRowMeansNoDayIsStored` became `aRefusedRowLeavesOutItsOwnDayOnlyAndTheReportNamesIt` (days 1 and 3 stored, day 2 named) and
`whenARowCouldNotBeReadTheBalanceIsLeftAloneBecauseItMayBeTheNewestRow` keeps its `NOT_DETERMINABLE` assertion but now also asserts that
the day before the refused row is stored. A refused row with a readable date on a file whose only balance cell is on that row now gives
`NOT_DETERMINABLE` (it was `NONE`): the file has a balance that was not stored.

Backwards compatible: no migration, no property, no change to the CSV format, the export or the backup.
