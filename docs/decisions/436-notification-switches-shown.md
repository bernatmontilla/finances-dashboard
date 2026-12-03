# 436: a save changes only the switches the form showed

Follow-up of the reviews of #412 (#318) and #425 (#319).

## The problem

`SettingsController.saveNotifications` stored every switchable kind that was not ticked as **off**, including kinds the form never showed. A
Settings page opened before an upgrade that adds a kind, then saved after it, switched the new kind off without the owner seeing it (hard rule 10).

## What changed

- The form posts which switch rows it showed: one hidden `shown` input per row, next to the `kind` checkbox in `settings.html`.
- `saveNotifications` builds `switches` only from the kinds in `shown` (on when also in `kind`). A kind that is not in `shown` keeps what is
  stored, or its default when nothing is stored. The server never guesses from what is missing.
- A `shown` or `kind` code that is not a switchable kind, or a `kind` that is not also in `shown`, answers 400 with `notifications.kind.invalid`
  and stores nothing.
- *Include amounts and names* is one checkbox that is always shown, so it keeps its behaviour (unticked = off). A post with no `shown` and no
  `kind` changes no switch.
- `NotificationService.save` already writes only the kinds it is given (an upsert per given kind), so it did not change.

No migration, no new configuration, nothing logged. Every existing `NotificationSettingsPagesTest` assertion is kept. One test needed a changed input:
`savingWithoutTheBoxTurnsTheSwitchOff` asserts the section has no `checked`. That held only because the earlier post (`include=yes`, no `kind`)
used to store every kind as off, which is the bug. The test now first posts both kinds as shown and unticked, then runs the same steps and the same assertion.
