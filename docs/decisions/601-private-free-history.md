# 601: Private free to spend over time

The same as the Business available history of #276 (`276-business-available-history.md`): one stored row per day from the day it ships, drawn
on the number's build-up page (`/build-up/private`). Planning round 6 answered yes, in bundle #638.

## What is shared and what is new

- `finances.sync.DailyHistory` is the one place the rules are: only today's row is written and replaced while the day lasts, a hidden figure
  stores nothing (unknown is not zero), a stale reading never replaces a good row, a stale day is left out of the line (a break). #276's
  `BusinessAvailableHistory` now extends it (same behaviour, same public methods, same table); `PrivateFreeToSpendHistory` is the second
  subclass. The two differ in the table, the column name and the headline result they take (`business()` or `privateNumber()`).
- `V58__private_free_day.sql`: `day` (primary key, a local date), `free_cents`, `reserved_cents`, `stale`, `recorded_at`. Derived data: not in
  the data export, in a backup (the whole database file); an older backup restores with the table empty (a test with a version 57 backup).
  Not pruned (about one row a day).
- It records where the business one does: the daily run (after the fetches are idle, before the checks), at start-up when the daily run is on,
  after *Sync now*, and after each successful reservation change in `ReservationsController`. A private reservation moves Private free to spend
  and a business one moves Business available, so both are recorded after every change (the one that did not change is rewritten with the same
  figure, harmless). Never on a GET. Each caller catches a failure and logs only the exception class (hard rule 11).
- The build-up page shows one history section for either number (`figureHistory`, same markup and `id`, its own words under
  `buildup.privateHistory.*`). The private section is shown only when the number is shown, like the business one needs a value.
- The reserved amount is stored; it is not drawn (that is #598, for Business available first).

## Limit

A row is a snapshot of the last time it was recorded that day (daily run, start-up, Sync now, a reservation change). A balance typed by hand, a
CSV import or a change of an account's kind or scope does not record, so a day's row can differ from what the headline showed at the end of that
day; the next recording replaces today's row and the next day adds its own. Not recording on those writes keeps the number of callers the same as
the business history's; add them if the owner wants the row to follow every change.

## Left out

Nothing new. History in the data export stays out (#599 asks for it for Business available).
