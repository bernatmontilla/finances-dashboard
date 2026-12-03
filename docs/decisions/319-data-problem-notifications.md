# 319: notifications about data problems

Row of M6 *simple and clear*. The channel is `318-notification-channel.md`; this row adds the first two real kinds and the check that sends
them. Closes #43 (a source that failed two days in a row).

## What was built

- **Two kinds**, both switchable and once per event: `CONSENT_ENDING` (`consent_ending`) and `SOURCE_FAILED` (`source_failed`). Settings,
  Notifications lists both switches by itself (it renders every switchable kind). Not four kinds: a switch per source would lengthen Settings
  for little gain; each source's streak still has its own subject.
- **`DataProblemNotifier`** (`finances.sync`) does the check; everything it sends goes through `NotificationService.send`. Its inputs come through
  a small `Facts` interface, so every case is tested exactly; `DataProblemFacts` reads the real stores.
- **When.** `SyncScheduler.runOnce`, after the bank sync: it waits until the after-tax and the private-expenses fetches it started are idle
  (polling once a second, at most the longer of the two clients' time limits plus 60 s), then checks. The check runs even when the cap was hit
  (a fetch still running is judged the next day). The wait and the check never throw out of `runOnce`; the next run is scheduled in the
  `finally` as before. Only the daily run checks, not "Sync now".
- **Consents.** `FreshnessService.expiringConsents(7)`, the same rules as the overview's 14 days (authorised, not past its date, session file
  present, feeds a linked account that is not archived). Subject `consent:<id>:<end date>`; a renewed consent has a new id and is announced
  again when its own end comes near.
- **Failure streak.** `DataProblemNotifier.streakStart` (pure): the failed attempts after the newest success of any trigger; it counts when the
  newest attempt failed and the local date of the first failure is at least a day before the local date of the newest one. A day with no attempt
  in between does not break it. The first failure's start moment is the subject (`bank:<account>:<instant>`, `after_tax:<instant>`,
  `private_expenses:<instant>`), so the third failing day sends nothing, and a success followed by two new failing days is a new event.
- **What is a failure.** Bank: `sync_run.outcome = 'failed'`. After-tax: a fetch with `ok() == false` (`older_than_known` is ok). Private
  expenses: `!ok()`, which includes `guarded`, because the freshness rule shows it as stale. An in-memory unrecorded failure is ignored.
- **Bank scope.** Each linked, non-archived account whose consent has not ended; an ended consent is announced as such and the figures already
  say *consent expired*. One message per account. `BankStore.runsSinceLastOk` orders by id (ids only grow; the text of a start moment does not
  sort when its fractions differ).
- **Texts** are in `messages.properties` (`notification.consentEnding.*`, `notification.sourceFailed.*`, plus the two kind labels), priority 4,
  linking to `/settings#bank`, `#after-tax` or `#private-expenses`. Off: the kind of event only. On: the names of the accounts the consent
  feeds, or the failing bank account's name. Never: an amount (there is none), a bank name, a holder, a person, an IBAN or a reason from the bank.
- **Logs.** The notifier logs at most the name of a step and the class of an exception.

## Assumptions

- The streak counts every trigger: a successful "Sync now" or *Test* means the source works again.
- "Two days in a row" is two local dates in one streak: with one daily run, the first message comes after the second failing run.
- A streak in which all 100 kept fetch records (after-tax, private expenses) or the 100 runs read for a bank account are failures loses its
  first failure with every new attempt, so its subject changes and it is announced again each day after that. A repeat is the lesser harm (the
  same reasoning as `318`); a streak that long means the owner has not acted on the first message in 100 days.
- The wait cap is a constructor value of `SyncScheduler`; the old six-argument constructor (no notifier) stays for the tests that start the
  fetches without a check.

## Not done here

Checking after "Sync now" or at start-up (#413), telling the owner when ntfy itself fails (#414), grouping several failing bank accounts into
one message (#415), and the other M6 kinds.
