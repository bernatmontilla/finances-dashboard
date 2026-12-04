# 266: a balance for every day of a CSV file

Replaces the "one balance per file" part of [9-csv-import.md](9-csv-import.md). The owner's answer is
in [plan-round-5.md](plan-round-5.md), decision 13: only when the file has a balance column, never over
a typed balance, never twice on re-import.

## What was decided

- A CSV file with a balance column gives one end-of-day balance per booking date (`ParsedFile.dailyBalances`,
  oldest first). `ParsedFile.balance()` stays the newest of them, for the preview.
- A day is stored only when the account's history has **no row on that date**, whoever made it
  (`AccountService.recordImportedBalances`). The table cannot tell a typed row from an imported one, so
  skipping every taken day is the safe reading of "never over a typed balance" (hard rule 10). The same
  file again adds nothing; an overlapping file adds its new days; an older file fills in behind a newer
  typed balance without changing the latest one (it sorts by date).
- A day's value: if every row of the day has a balance and they agree, that value; if not, the balance of the
  row that ends the day: the first row of the day in a newest-first file, the last row in an oldest-first file,
  and only when the dates of the whole file never go against that order. When the row that ends the day has no
  balance, or the order cannot be told, the day is left out: another row's balance is not the end of the day.
  When the left-out day is the newest, the result is `NOT_DETERMINABLE`, and the other days that could be told
  are still stored. A day on which no row has a balance is not a day of the history.
- A file with a refused row stores no day (the refused row may be the last of any day).
- On a debt, one negative balance refuses the whole list (`REFUSED`): the sign convention of the file does
  not fit the amount owed, and storing some days only would be a guess.
- `BalanceResult` still describes the newest day. `OLDER` now means "the history already has another
  balance on that date". The report adds how many days were added and how many left alone.
- One query reads the account's existing balance dates; the inserts run in one transaction.

## Spec changes to existing assertions (hard rule 3)

Storing every day changes what these tests said about one balance per file:
`aTabFileWithABalanceColumnImportsOnceUpdatesTheBalanceAndNotTwice` (3 entries, not 1),
`theBalanceOfTheNewestRowIsUsedWhateverTheOrderOfTheFile` (the 02-06 day is stored too) and
`anOldFileNeverPushesANewerBalanceOutAndTheOwnersEntriesStay` (the old day is now added, `UPDATED`).
The guarantees they stand for (the latest balance stays the typed one, nothing typed is overwritten) are
asserted by the same tests and by new ones.

## Not done (separate issues)

Marking imported rows so a later file can complete a part-day balance (#533); not bringing back an
imported day the owner removed (#534); days from a file with refused rows (#535).

Backwards compatible: no migration, no property, no change to the CSV format, the export or the backup.
