# 168: pause and resume an income source

Part of the M7 bundle #551. A repeating source could only be ended with an end date.

- **What a pause is**: a stretch of months in which the source expects nothing. Table `income_pause` (V52): `from_month` (the month it was paused in) up
  to `until_month` (the month it was resumed in, empty while paused). Only `IncomeService.pause/resume` write it. Pausing keeps the source, its
  payer, its schedule and every choice; earlier months keep the expectation they had.
- **Why stretches and not one `paused_at`**: after a resume the months of the pause would otherwise show "expected €X, received €0" again, which
  is a wrong figure in the past. With stretches a past pause stays a pause. A pause and a resume in the same month leave no row; the unique
  partial index allows one open pause per source.
- **What still counts**: income is worked out from the booked rows, so a payment that arrives from the payer of a paused source still counts
  for it (it just is not "expected"). The attribution (`IncomeAttribution`) is not changed.
- **Where it shows**: `IncomeMonth.SourceMonth.paused()` for the month shown ("paused in this month"), and *Paused: nothing is expected until you
  resume it* with *Resume* while a pause is open. `ForecastService` reads expected amounts from `IncomeService.month`, so a paused source adds no
  income event. *Pause* is offered for a repeating source of the owner's (not the built-in one, not an irregular one, whose expected amounts the
  owner enters per month).
- **Export**: `income_pauses.csv`, the 43rd and last entry (`docs/contracts/data-export-csv.md`); the tests that pinned the length of the zip and
  the "Nth to last" positions moved by one, which is exactly what adding a file at the end does.
- **Page of another month**: the *paused until you resume it* word shows only in a month the source was paused in; *Resume* is in the menu whenever a pause is open.
