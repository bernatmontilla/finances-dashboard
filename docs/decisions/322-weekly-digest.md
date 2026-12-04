# 322: the weekly to-do digest

Row of M6 *simple and clear*. The channel is `318-notification-channel.md`, the other kinds are `319`, `320` and `321`; this row adds the last
kind of `PRODUCT.md` *Notifications*: once a week, how many rows wait in the inbox and how many proposals wait.

## What was built

- **Kind** `WEEKLY_DIGEST` (`weekly_digest`), switchable and once per event. Settings lists its switch by itself (it renders every switchable kind).
- **Counts** come from the helpers the pages use, so a message cannot disagree with a page: `TransactionService.reviewInboxCount()` (it uses
  `INBOX_LISTED_WHERE`, so the inbox start date of #309 applies), `TransferService.proposalCount()` and `FixedCostProposalService.proposals().size()`.
  The date applies to the inbox count only: decision 309 put it on the inbox alone, and a date filter on proposals would make the message disagree
  with the pages it points to. `WeeklyDigestFacts` reads them; a test hands in fixed counts through `WeeklyDigestNotifier.Facts`.
- **Message.** Priority 3, links to `/review`, title *Weekly to-do*, one text line with the three counts and singular/plural right (`choice`). Counts
  are neither amounts nor names, so the text is the same with *include amounts and names* on or off.
- **Once a week.** The event's subject is `weekly_digest:<ISO week-based-year>-W<ww>` of the *latest due moment that is not after now*
  (`WeeklyDigestNotifier.latestDue`). `notification_sent` then makes it at most one message per ISO week, even when the owner moves the day within a
  week. No new state table. Nothing is sent, and nothing stored, when all three counts are zero, so a week that was all zero at the due moment can
  still send later that week when a check finds something waiting (still at most one message per week).
- **When.** Day (ISO, 1 = Monday to 7 = Sunday) and time (`HH:mm`) in `notification_settings` (`V37`, `digest_day` default 7, `digest_time` default
  `19:00`), in the application's time zone (the clock's zone, as `SyncScheduler` uses).
- **Scheduler.** `WeeklyDigestScheduler` has a daemon thread of its own (the owner's time is not 04:30) and is gated by `finances.sync.enabled`, so
  tests and the demo start no thread. At start-up it checks once: that makes up a week missed while the application was down, once, for the latest
  week only (older weeks' counts no longer exist). Then every run queues the next due moment, reading the schedule from the database each time, whatever
  went wrong in the run (an unreadable schedule is retried in an hour). `SettingsController` calls `reschedule()` after a save that changed the
  day or time; it replaces the queued run. `SyncScheduler` is not touched.
- **Settings.** In the existing form: `digestDay` (a select of the seven days) and `digestTime` (`type="time"`). A form without the fields keeps the
  stored values. A day outside 1 to 7 or a time that is not `HH:mm` answers 400 with the page, an error next to the field (with `aria-invalid`), and
  stores nothing (not the include switch, the threshold or the kinds). Saved in the same transaction as the rest; `changed_at` moves with them.
- **Logs.** The notifier logs at most the class of an exception; `NotificationService` still logs only the kind.

## Contracts (hard rule 4, all additive)

- Database: `V37__weekly_digest.sql` adds two columns with defaults to `notification_settings`; no existing value changes. They are in a backup (the
  whole file); a backup from before `V37` restores with Sunday 19:00 (`BackupServiceTest`).
- Data export: `digest_day` and `digest_time` are the last two columns of `notification_settings.csv`; the zip keeps its entries and order and the
  contract stays version 1 (`docs/contracts/data-export-csv.md`).
- Tests changed with the spec (not loosened): the list of switchable kinds has nine (`NotificationServiceTest`); the export's columns and the
  "every kind shown and unticked" form of `NotificationSettingsPagesTest` include the new column and kind; the free-to-spend column is now the third of
  five, not the last (`DataExportTest`).

## Left out

#464 (retry a failed digest within the week), #465 (leave out zero parts of the sentence), #466 (count proposals from the inbox start date),
#467 (a digest event in the demo data).
