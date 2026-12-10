# 534: an imported balance day the owner removed stays removed

Part of bundle #642 (M8). Needs the mark of [533-imported-balance-rows.md](533-imported-balance-rows.md).

## What was decided

- Migration `V61__balance_import_removal.sql`: a new table `balance_import_removal (account_id, balance_date, removed_at)`, one row per
  account and date. A new table only; no existing row changes.
- `AccountService.removeBalance` writes a row when the row it removes is **marked imported** (#533). A typed, corrected (the owner's
  correction clears the mark), bank or older unmarked row leaves no mark: what the owner entered is not "an import they declined".
- `AccountService.recordImportedBalances` leaves out a date that has a mark **and** no row. It is counted apart
  (`ImportedBalances.removed`, `ImportReport.balanceDaysRemoved`) and not as "left alone because the history already had a balance",
  which would be untrue. When the newest day of the file is such a day the result is `REMOVED` (`import.balance.removed`).
- The mark is for the date only: a later file with another value for that date is left out too. The owner can always type a balance on
  that date (the mark only stops imports) and removing it again changes nothing.
- Only `removeBalance` writes the table and only `recordImportedBalances` reads it. No sync, import, restore or migration deletes a row
  (hard rule 10); the table is in the backup file (the whole database) and an older backup (database version 58) restores with it empty.
  Not in the data export, like the saved CSV mappings: it is bookkeeping about imports, not something the owner entered.

## Not done

There is no "bring it back" action: typing the balance is the way. File a new issue if the owner wants one.
