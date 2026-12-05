# 328: archived accounts in past net worth

Owner decision (planning round 5, item 12): from now on an archive date is stored; past net worth counts the account as it was until
then; accounts archived before keep today's behaviour and no date is guessed.

- Migration `V48__account_archived_on.sql` adds `account.archived_on` (a plain ISO date). `AccountService.archive` stores today, keeps the
  date of an account that is archived already, and `unarchive` clears it. An account archived before the migration has none.
- Past days: the archived account counts on the days **before** its archive date and not on or after it, so the last point of the line is
  never different from today's figure (today does not count archived accounts). `NetWorth.Line` got `until`; an archived line is no
  reason to end the chart (only accounts in use end it), and an archived account that never had a balance is ignored. A day on which an
  archived account had no current value before its date is a break in the line, never zero, like any other account.
- The chart's table and caption need no change: they describe the days drawn.
- Runway history (decision 127) is left as it is: this issue is about net worth.
- Data export: `accounts.csv` gets `archived_on` at the end (the contract only allows columns added at the end); empty when the account is not
  archived or has no date. The backup is the database file, so the new column comes with it and an older backup restores as before (the
  migration adds the column).
