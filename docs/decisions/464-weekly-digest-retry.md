# 464: retry a failed weekly digest within the same week

Part of the M7 notifications bundle (#546). The digest is `322-weekly-digest.md`; before this, a failed send was tried again only at the next
start-up or the next due moment, a week later.

## What was built

- **`WeeklyDigestNotifier.check()` now returns a boolean**: *worth trying again*. True when the send failed (`NotificationService.Outcome.FAILED`) or
  the check itself threw (the counts could not be read). False when the digest was sent, was already sent this week, is switched off, has no channel,
  or nothing waits. The rules of what is sent are unchanged.
- **`WeeklyDigestScheduler` queues a retry** after a true: 1, 2, 4, 8 and then every 12 hours (`retryAfter(failures)`), counted in failed checks in a
  row. A retry is only queued while it falls **before the next due moment**; when the next due moment comes first, that run takes over and the
  count starts again. So a failure is retried within the week it belongs to and never leaks into the next week's event. A good check, or a
  saved change of day or time (`reschedule()`), resets the count.
- **Same event, so still at most one message per week.** The retry calls the same `check()`: the subject is the week's, `notification_sent` stores
  only a send that went well, so a retry after a failure sends it once, and a retry after a success finds the event stored and sends nothing.
- **Why the backoff.** A ntfy server that is down for a day would be called 24 times at an hourly rate; the growing wait keeps it to five tries
  in the first 27 hours and two a day after, without a stored retry state: the count lives in the scheduler's memory. A restart checks once at start-up
  anyway (decision 322), which is a try too.
- Logs: unchanged. The notifier logs at most the class of an exception, `NotificationService` only the kind of a failed send.

## Contracts (hard rule 4)

No migration, no setting, no export or backup change. Test changes with the spec, not loosened: the overriding `check()` of
`WeeklyDigestSchedulerTest` returns the boolean now.

## Left out

Nothing new. #466 (count proposals from the inbox start date) and #467 (a digest event in the demo data) stay as filed.
