# 533: imported balance rows are marked, so a later file can complete a day

Follows [266-balance-per-csv-row.md](266-balance-per-csv-row.md), which could not tell a typed row from an imported one and so left
every taken date alone. Part of bundle #642 (M8).

## What was decided

- Migration `V60__balance_imported.sql`: `balance.imported integer not null default 0` (0 or 1). A new column only; no existing row
  changes. **Every row that exists now is 0**: it cannot be told from a typed one, so it is never replaced (hard rule 10). Rows made
  by `AccountService.recordImportedBalances` are 1; `addBalance`, `addBankBalance` and a correction are 0 (`correctBalance` clears the
  mark: what the owner corrects is theirs from then on, as it already clears the bank columns).
- A day of a file is **partial** when its date is the oldest or the newest booking date of that file: the export may have started or
  ended in the middle of that day. A day between them is whole.
- An incoming day that is not partial **replaces** the stored value of its date when every row on that date is marked imported and no
  one of them already holds that value. The newest row of the date (highest id) is updated and its `entered_at` is the import time;
  no row is added or deleted. Anything else is as in 266: a date with a typed, corrected, bank or unmarked row is left alone; the same
  value adds nothing; a partial day never replaces an imported one (the later file may end mid-day as well, and which of two partial
  values is later cannot be told).
- The report counts the replaced days apart (`ImportReport.balanceDaysCompleted`, `ImportedBalances.completed`): they are in neither
  *added* nor *left alone*. The result for the newest day is `UPDATED` when it was replaced.

## Compatible

Migration is additive. The data export (`balances.csv`) and its contract are unchanged: the mark is internal. The backup is the whole
database file, so an older backup (database version 59) restores and migrates with every row at 0. The `ImportedBalances` and
`ParsedFile.Balance` records keep their old constructors (a day is partial unless a caller says it is whole), so existing callers and
assertions are unchanged.

## Partial days and the future (review of record)

A refused row dated in the future is not one of the file's days: it does not count as the file's newest date. Otherwise today's
balance, which a file may end in the middle of, would look like a whole day and could replace an earlier import's value for today.

## Not done

Not bringing back an imported day the owner removed: #534. Days next to a refused row: #535.
