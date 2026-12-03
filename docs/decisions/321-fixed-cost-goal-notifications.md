# 321: notifications about fixed costs and goals

Row of M6 *simple and clear*. The channel is `318-notification-channel.md`, the data-problem kinds `319-data-problem-notifications.md`, the money
warnings `320-money-warning-notifications.md`. This row adds three kinds that tell the owner when a fixed cost or a savings goal needs them.
It covers the notification part of #286.

## What was built

- **Three kinds**, all switchable and once per event: `FIXED_COST_PRICE_CHANGED` (`fixed_cost_price_changed`), `FIXED_COST_MISSING`
  (`fixed_cost_missing`) and `GOAL_UNDER_WATER` (`goal_under_water`). Settings, Notifications lists the switches by itself.
- **`FixedCostGoalNotifier`** (`finances.sync`) does the check; everything it sends goes through `NotificationService.send`. Its inputs come through a
  small `Facts` interface, so every case is tested exactly; `FixedCostGoalFacts` reads the real services. It runs in `SyncScheduler` after
  `MoneyWarningNotifier.check()`, each in its own try, and each of its three steps (`price`, `missing`, `goals`) is tried on its own. Only the daily run
  checks; checking after "Sync now" is #413 (and #460, filed from the left-out list).
- **"Fell behind" means under water**, not "the monthly amount needed went up by a set share". Under water exists already (`Saving.underWater`, shown
  as `SavingsGoalStanding.underWater()`) and decision 126 names it as #286's notification, so the page and the message use one rule. The other reading
  would need a stored baseline per goal and an owner-set share, which is owner-entered data (backup and export); it is left out (#457).
- **Price change.** `FixedCostService.flags()` with `isPriceChange()`, exactly as the fixed costs page shows it (running, has a counterparty, the
  tolerance of decision 22, not kept). Subject `fixed_cost_price:<fixedCostId>:<transactionId>`: each differing charge is sent once; after *Keep* the flag
  is gone, and a later differing charge is a new transaction, so a new event. No stored state.
- **Missing charge.** The same flags with `isMissing()` (flagged only after `expected + 7 < today` and once the accounts delivered data after it).
  Subject `fixed_cost_missing:<fixedCostId>:<yyyy-MM of FixedCostFlag.month>`: one message per occurrence. No stored state.
- **Goal under water, an episode per goal.** New table `notification_goal_episodes (goal_id, started_at)`; the subject is
  `goal_under_water:<goalId>:<started_at>`. A goal is *under water* when it is open, active, has a share, sits on an account that is not archived, the
  account has a balance, and `SavingsGoalStanding.underWater()` holds; it is *covered* when the same holds but it is not under water. Under water opens
  the episode (an open one keeps its start) and sends; covered ends it. A goal with no balance, a paused goal, a goal without a share and a goal on an
  archived account are *unknown*: nothing is sent and an open episode stays (unknown is not "back above"). An episode of a goal that is not in the list of
  open goals any more (reached or removed) is deleted, so a reopened goal sends again. A failed send keeps the episode, so the next day tries the same
  subject. A kind switched off leaves its episodes as they are (the same as #320).
- **Texts** are in `messages.properties` (`notification.fixedCostPrice.*`, `notification.fixedCostMissing.*`, `notification.goalUnderWater.*` and the three
  kind labels), priority 4, linking to `/fixed-costs` and `/goals`. Off: "A fixed cost changed price", "A fixed cost did not arrive", and for a goal the
  owner's own label as typed ("Savings goal {0} is under water"). On: the fixed cost's name and amounts (the charged and the stored amount; the expected
  date and the stored amount), and for a goal the account's shortfall. Never an IBAN, a person, a counterparty or an account name, also with the
  switch on. `NotificationPrivacyTest` has a fixture per kind.
- **Logs.** The notifier logs at most the name of a step and the class of an exception.

## Contracts (hard rule 4, all additive)

- Migration `V36__goal_notification_episodes.sql`: one new table. An older backup restores with no goal episode (`BackupServiceTest`,
  `MigrationV36Test`).
- Data export: unchanged. `notification_goal_episodes` is not exported, like `notification_episodes` and `notification_sent`: it records what was
  sent, not what the owner entered. No new owner-entered data, so nothing new in the backup contract or `docs/contracts/`.
- Existing assertions changed with the spec: `NotificationServiceTest` lists the switchable kinds (eight now); `NotificationSettingsPagesTest`'s
  "every kind shown and unticked" post lists the three new kinds too, otherwise they stay on and the page shows `checked`.

## Assumptions

- One message per goal, not per account: the goal's name is the owner's own label and may be sent, an account name may not by default.
- A stale balance or a stale flag is still checked: the pages show it with its stale mark and the default text carries no figure (as in #320).
- Business fixed costs are included: the flags and the overview line already cover both scopes.
- A bank correction that re-ids a flagged charge may announce it once more; a repeat is the lesser harm (as in #319 and #320).

## Left out

- The monthly amount needed going up by a set share (#457); a goal's target date passing unreached (#458); the counterparty or account name with the
  switch on (#459); a check after "Sync now" (#460); the events in the demo data (#461).
