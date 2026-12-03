# 320: notifications about money warnings

Row of M6 *simple and clear*. The channel is `318-notification-channel.md`, the first kinds and the daily check are
`319-data-problem-notifications.md`; this row adds three kinds that tell the owner when money needs attention. Covers #195.

## What was built

- **Three kinds**, all switchable and once per event: `BUDGET_PASSED` (`budget_passed`), `FREE_TO_SPEND_LOW` (`free_to_spend_low`) and
  `FORECAST_LOW` (`forecast_low`). Settings, Notifications lists the switches by itself (it renders every switchable kind).
- **`MoneyWarningNotifier`** (`finances.sync`) does the check; everything it sends goes through `NotificationService.send`. Its inputs come through
  a small `Facts` interface, so every case is tested exactly; `MoneyWarningFacts` reads the real services. It runs in `SyncScheduler` right after
  `DataProblemNotifier.check()`, each in its own try, so neither can stop the other or the next run. Only the daily run checks (a budget passed at
  noon is announced the next morning); checking after "Sync now" is #413.
- **Budget passed.** A row of `BudgetService.month(thisMonth())` with `progress().over()`, the rule the budgets page shows (spent plus fixed costs
  still to come above the limit; exactly at the limit is not over). Subject `budget:<categoryId>:<yyyy-MM>`: the month in the subject is the
  once-per-month rule, so no stored state is needed. Archived categories are skipped (a category with a limit this month cannot be archived, so
  this only guards).
- **Free to spend low.** `HeadlineService.headlines().privateNumber().result()`; low when shown and `total < 0 || total < threshold`, strictly
  below on both sides, like `ForecastService.warns`. The threshold is `notification_settings.free_to_spend_below_cents` (0 = only below zero).
- **Forecast low.** `ForecastService.warns(estimate(headlines))` and nothing else, so the overview's warning and the message cannot disagree. The
  threshold stays `finances.forecast.warn-below-euros`; moving it to the settings page is #210, not M6.
- **Once until it is back above (an episode).** New table `notification_episodes (kind, started_at)`. A low figure opens an episode when none is
  open and sends with the subject `free_to_spend:<started_at>` (or `forecast:<started_at>`), so the days that follow send nothing
  (`ALREADY_SENT`). A shown figure that is not low closes the episode, so the next drop sends again with a new subject. A hidden figure (no
  balance, forecast hidden) sends nothing and changes nothing: unknown is not "back above". A failed send stores no sent event and leaves the
  episode, so the next daily check tries the same subject. A kind switched off leaves its episode as it is; switched on again while the figure is
  still low, it sends then.
- **Threshold field.** Settings, Notifications, in the form that already saves the include switch and the kinds (`POST /settings/notifications`,
  field `freeToSpendBelow`). Parsed by `Money.parse` (euro only, so there is no other currency to refuse); empty is 0; below 0, above
  1,000,000.00 or not an amount answers 400 with the settings page and changes nothing (the include switch and the kinds stay too). A form
  without the field keeps the stored value. It is saved in the same transaction as the include switch, and `changed_at` moves with it.
- **Texts** are in `messages.properties` (`notification.budgetPassed.*`, `notification.freeToSpend.*`, `notification.forecast.*`, and the three
  kind labels), priority 4, linking to `/budgets`, `/` and `/forecast`. Off: the kind of event, and the owner's own label for a budget (as typed);
  the free-to-spend and forecast titles say *below zero* or *below your threshold / the warning line* without a figure, and never the threshold's
  amount. On: only the amount (what a budget is over by, the figure, the lowest point and its date, as `Money.format()`). Never: an account name,
  a counterparty, a fixed-cost name, a person or an IBAN. `NotificationPrivacyTest` has a fixture per kind.
- **Logs.** The notifier logs at most the name of a step and the class of an exception; `NotificationService` still logs only the kind.

## Contracts (hard rule 4, all additive)

- Migration `V35__money_warning_notifications.sql`: one column with a default and a check on `notification_settings`, one new table. An older
  backup restores with threshold 0 and no episode (`BackupServiceTest`, `MigrationV35Test`).
- Data export: `free_to_spend_below_cents` is the **last column** of `notification_settings.csv`. No new file, the 35 entries keep their order, the
  contract stays at version 1 (`docs/contracts/data-export-csv.md`, `ExportContractTest`). `notification_episodes` is not exported, like
  `notification_sent`: it records what was sent, not what the owner entered.
- An existing assertion changed with the spec: `NotificationServiceTest` expected exactly two switchable kinds, and
  `NotificationSettingsPagesTest` used `budget_passed` as an example of a kind that cannot be switched; both kinds are switchable now.

## Assumptions

- The threshold lives in `notification_settings`: it is a notification setting, and that table is already in the backup and the export.
- A stale figure is still checked: the overview shows it with its stale mark, and the forecast warning already ignores staleness. The default
  message carries no figure, so it makes no claim about the figure's age.
- The same episode moment is the subject, so a restore of a backup taken during an episode can send once more for it; a repeat is the lesser harm.

## Left out

- A warning *near* a budget limit (#438); a free-to-spend or forecast warning for the business scope (#439); a check after "Sync now" or at
  start-up (#413); the forecast threshold in Settings (#210).
