# 458: a notification when a savings goal's target date passes

Part of the M7 notifications bundle (#546). The channel is `318-notification-channel.md`; the goal kind it extends is
`321-fixed-cost-goal-notifications.md`.

## What was built

- **Kind** `GOAL_PAST_DATE` (`goal_past_date`), switchable, once per event, priority 3. Settings, Notifications lists its switch by itself.
- **Rule: the goals page's own flag.** A goal is listed when `SavingsGoalStanding.pastDate()` holds (open, with a target date before today) and
  `targetMet()` does not. The page and the message use one rule. A goal whose balance already meets the target is left out: the page shows
  *Target met* and the owner only has to mark it reached, so "past its date and not reached" would be false for it. A goal with no balance is
  listed (the page flags it too; the default text makes no claim about a figure). A paused goal is listed: the page flags it as well. A goal on
  an archived account is left out, as for *under water*.
- **Once per goal and date, no stored state.** Subject `goal_past_date:<goalId>:<targetDate>`. A goal moved to a later date that then passes is a
  new event; a goal reopened with the same date is not announced twice. A failed send stores nothing, so the next daily run tries again.
- **Where.** `FixedCostGoalNotifier` has a fourth step `pastDate`, tried on its own like the other three; `FixedCostGoalFacts.pastDateGoals()` reads
  `SavingsGoalService.everyAccountWithGoals()`.
- **Text.** Off: the title *Savings goal {goal} is past its target date* (the owner's own label, as typed) and a line that points to the goals page;
  no amount and no date. On: also the target amount and the date. Never an account name here, an IBAN or a person.

## Contracts (hard rule 4, all additive)

No migration, no new table, no column, no export or backup change: a kind with no stored switch is on, and the subject is stored in
`notification_sent` like every other event. `docs/contracts/` is unchanged.

## Assumptions

- The first daily run after the update announces each goal that is already past its date, once. Not announcing old goals would need a cut-off the
  spec does not give; one message per goal is the lesser harm.
- Tests changed with the spec, not loosened: the list of switchable kinds in `NotificationServiceTest` has the new kind, and the "every kind shown and
  unticked" post of `NotificationSettingsPagesTest` lists it too.

## Left out

`docs/product/PRODUCT.md` (the lead's file) lists *a savings goal fell behind* but not this kind; the lead may add a line.
