-- Issue #210 (docs/decisions/210-forecast-threshold-in-settings.md): the owner sets the forecast warning threshold in Settings. Additive only:
-- one nullable column; no existing row changes value.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as the last column of notification_settings.csv):
--   notification_settings.forecast_warn_below_cents: the threshold, in cents, below which the overview and the notification warn about the lowest
--   expected balance. NULL (the default, and what an older backup gets) means the owner has not set one: the configuration property
--   finances.forecast.warn-below-euros applies, as before.
alter table notification_settings add column forecast_warn_below_cents integer
    check (forecast_warn_below_cents is null or forecast_warn_below_cents between 0 and 100000000);
