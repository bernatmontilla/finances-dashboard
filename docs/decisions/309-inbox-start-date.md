# 309: inbox start date

Issue #309 (M6). The review inbox only asks about transactions booked on or after an **inbox start date**. The owner has every past
transaction without a category; sorting them by hand never ends.

## Decisions

- **Store.** A one-row table `review_inbox_start` (`V33__inbox_start.sql`), like `appearance` (decision 305): `start_date` (ISO date) and
  `changed_at` (UTC, empty until the first save). The migration inserts `date('now', 'start of month', '-1 month')`: the first day of the previous
  month in UTC at the moment it runs (SQL has no app clock; at a month boundary it can be one day off, and the owner can change it). It is written
  only by `finances.categories.InboxStartService` and never cached, because a restore swaps the database under the running app.
- **Two `where`s.** `TransactionService.REVIEW_INBOX_WHERE` is unchanged: it is also the guard of the remembered-rule writes and of "would also
  catch N" (decision 92), and rules apply to old rows exactly as before. `INBOX_LISTED_WHERE` adds `booking_date >= start` (the date read inside
  the query, one statement, nothing stale after a restore). It is used by the inbox page, `reviewInboxCount()` (menu and overview counts),
  `reviewInboxCount(scope, from, to)` (the monthly review's *Still to do*), and in `CategoryService` by the counterparty view (`source()`,
  `inboxOfCounterparty`) and the insert guard of `setHandForCounterparty`: a posted id from before the date is skipped, not set and not counted.
- **Older rows.** `TransactionService.olderUncategorisedCount()` uses the inbox's own definition with `booking_date < start`. The inbox shows
  "N older rows are not categorised" only when N > 0, linking to `/transactions?to=<start - 1>&category=none` until the history clean-up (#311)
  exists (it now links to `/history-cleanup`, decision 311). The transactions page's "No category" filter also lists rows the owner skipped or marked "no category", so its list can be a little longer
  than N (not changed: `TransactionFilter` is left alone).
- **The setting.** A section `#inbox-start` on `/categories` (the Settings hub links there under categories and rules): `POST /categories/inbox-start`.
  A missing, unreadable or future date (after today in the app's zone) answers 400 and stores nothing: a future date would silently empty the inbox,
  new rows included. The message is shown inside the section, next to the field (which gets the focus), not at the top of the long page. Only "Inbox start date changed" is logged.
- **Reviews.** Nothing changes in the monthly and yearly figures: uncategorised rows were always summed on the "No category" line, whatever the
  date. For a month before the start date *Still to do* counts 0 inbox rows and keeps its link to the month's rows without a category.
- **Export and backup.** `inbox_start.csv` is added as the last zip entry (`start_date`, `changed_at`); the first 32 entries are unchanged, the
  contract stays at version 1. A backup is the whole database file, so it carries the row; an older backup is migrated on restore and gets the
  default as of that moment.
- **Texts.** `review.intro` and `review.empty` now name the start date; they no longer claim "every booked transaction".

## Tests

- Tests with fixed past booking dates pin the start date in their setup (`2000-01-01`): the migration default follows the real clock, not the test
  clock, and without this they would start failing as time passes. Six existing test classes got that one line; no assertion of them changed.
- `DataExportTest`: three position assertions follow the new last entry ("appearance.csv is last" becomes second to last; "debt_terms.csv" and
  "debts.csv" move one place from the end; the spec changes the entry list, hard rule 3), and the two exact entry lists gain `inbox_start.csv`.

## Left out

- Restyling the inbox rows as cards (#390), a Settings hub entry for the date (#391), pointing the older-rows link at the history clean-up (#311).
