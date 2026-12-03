# 414: a failing notification channel is shown on the overview

## Decision

When the newest notification attempt failed and a channel is configured, the overview's *Needs you* card
shows an item (`#notification-channel`, `class="warning"`) with the reason, the time of the attempt and a
link to Settings, Notifications. No message is sent about it: the channel is what failed.

## Why this way

- One rule for the overview and Settings: `NotificationService.failure()`. Only the failed newest attempt
  counts, never the age of the last message (decision 318): weeks without an event are normal, so there
  is no age cutoff and the item stays until a send succeeds.
- A failed *Send a test* counts, as the Settings stale mark already treats it.
- `NotificationViews.failure(service, zone)` builds the same `FailureView` Settings uses, so the reason
  text is the same `notifications.reason.*` text and an unknown code becomes `unexpected`.
- The page shows no status code (Settings has it), no address, no token and no message. The overview
  only reads stored attempts: it sends nothing and adds no log line (hard rule 11). Nothing is cached.

## Left out

"Failing since" or a count of failures in a row; the failure in the menu or bottom-bar badge; demo data
with a failed channel.
