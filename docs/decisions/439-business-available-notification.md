# 439: a notification when Business available is low

Part of the M7 notifications bundle (#546). The owner decided in planning round 5 (`plan-round-5.md`, comment on #439): **only one business warning**:
*Business available* goes below zero or below a threshold the owner sets. `docs/product/PRODUCT.md` *Notifications* has the line. It mirrors Private
free to spend (`320-money-warning-notifications.md`); the other candidates (a business forecast warning, business budgets) are not built.

## What was built

- **Kind** `BUSINESS_AVAILABLE_LOW` (`business_available_low`), switchable on its own, once per event, priority 4. Settings lists its switch by itself.
- **The figure is the overview's**: `HeadlineService.headlines().business().result()`, shown only when there is a business number (an after-tax source is
  configured and has a value, as on the overview); low when `total < 0 || total < threshold`, strictly below on both sides, as for Private free to spend.
  A hidden figure sends nothing and changes nothing (unknown is not "back above").
- **Once until it is back above (an episode)**, exactly like free to spend: a low figure opens an episode (`notification_episodes`, keyed by kind, so
  it is not the private one) and sends with the subject `business_available:<started_at>`; the days that follow send nothing; a shown figure that is not
  low closes it, so the next drop sends again. A failed send keeps the episode so the next day tries the same subject.
- **Own threshold.** `notification_settings.business_available_below_cents` (migration `V40`, default 0 = only below zero), saved by the form that
  already saves the other settings (`POST /settings/notifications`, field `businessAvailableBelow`), parsed by `Money.parse`, 0 to 1,000,000.00 euro; empty
  is 0; anything else answers 400 with the page, the error next to the field, and stores nothing (not the other threshold, the include switch or the kinds).
  A form without the field keeps the stored value. The label is *Warn when Business available is below (in euro)*; the help says that without an
  after-tax source there is no figure and nothing is sent.
- **Text.** Off: *Business available is below zero* or *below your threshold*, a line that points to the overview, no figure and never the threshold's
  amount. On: also the figure (*It is -€50.00.*). **Stale (issue #463, hard rule 9):** a figure with a stale part (the overview's `isStale`, which covers
  the after-tax value's age) carries no amount even with the switch on, and the usual sentence that the numbers may be out of date; the subject does not
  change with it. Never an account name, a counterparty, a person or an IBAN: business accounts are not counted in it anyway.
- **Where.** `MoneyWarningNotifier` has a step `business-available` after `free-to-spend`, tried on its own; `MoneyWarningFacts.businessAvailable()`
  reads the headline.
- **Business fixed costs from the bookkeeping tool** (#175) are shown only and never subtracted from Business available (plan round 5), so they change
  nothing here.

## Contracts (hard rule 4, all additive)

- Migration `V40__business_available_notification.sql`: one column with a default and a check on `notification_settings`; no existing value changes. An
  older backup restores with threshold 0 (`BackupServiceTest`, `MigrationV40Test`); a backup keeps the threshold (it is the whole database file).
- Data export: `business_available_below_cents` is the **last column** of `notification_settings.csv`. No new file, the 35 entries keep their order, the
  contract stays at version 1 (`docs/contracts/data-export-csv.md`, `DataExportTest`).
- The episode of the new kind is a row of the existing `notification_episodes`; not exported (it records what was sent, not what the owner entered).
- Tests changed with the spec, not loosened: the newest database version is read from the migrations (`NewestMigration`), nothing to change there; the list of switchable kinds
  (`NotificationServiceTest`), the "every kind shown and unticked" post and the export's settings row (one more trailing value) in
  `NotificationSettingsPagesTest`, the export's column list in `DataExportTest`, the stale-kind list in `NotificationPrivacyTest`.

## Left out

A business forecast warning and business budget warnings: the owner chose one business warning only. A check after "Sync now" or at start-up stays
with #413 as for the other money warnings; the threshold in a settings section of its own is not needed (it sits next to the private one).
