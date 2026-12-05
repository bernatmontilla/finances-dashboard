# 210: the forecast warning threshold on the settings page

Part of the M7 bundle #551.

- **Stored value, property kept**: a new nullable column `notification_settings.forecast_warn_below_cents` (V54, additive). `NULL` means the
  owner set nothing and `finances.forecast.warn-below-euros` applies exactly as before, so an installation that uses the property, and an older
  backup, behave as they did. A value the owner saved (also `0`) wins over the property. Emptying the field stores `NULL` again.
- **Where it lives**: `notification_settings` already holds the two money-warning thresholds (#320, #439) and the forecast warning is one of
  those warnings (it also drives the `forecast_low` notification), so it is one more column there, not a new table. `NotificationService`
  is the only writer (`saveForecastWarnBelow`); `ForecastService.warnBelow()` reads it on every call (a restore swaps the database file under
  a running application), so the overview, the forecast page and the notification all use the same figure.
- **Settings page**: its own section *Forecast warning* (`/settings#forecast`, `POST /settings/forecast`), not inside *Notifications*: the
  overview warns whether or not a notification channel is configured, and that section is empty without one. A value that is not an amount
  from 0 to 1,000,000.00 euro is refused with 400, the field keeps what was typed. Cents are allowed, as for the other two thresholds.
- **Contract kept**: the data export gets one column at the end of `notification_settings.csv` (`forecast_warn_below_cents`, empty when none
  is set); columns are only added at the end (`docs/contracts/data-export-csv.md`). Three existing assertions that pinned the old last column
  of that file (`DataExportTest` twice, `NotificationSettingsPagesTest` once) now name the new last column: the spec changes exactly that.
