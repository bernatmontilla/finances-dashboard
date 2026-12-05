# 209: the forecast of Private free to spend

Decisions for the part of the M7 bundle #551 that adds *Private free to spend* next to the balance forecast.

- **Definition**: the free-to-spend figure of a day is the forecast balance of that day minus what the open private reservations hold
  back on that day. A reservation holds `Reserving.reservedOn` (the same rule the headline uses) on every day *before* its due date;
  on its due date the forecast already takes its full amount out of the balance as an event, so it stops holding. An overdue one holds
  nothing, because its event is already on the first day. On the first day the figure is therefore the headline number of that day
  (a test pins this).
- **Where it lives**: `Forecast.Hold` and the two extra fields of `Forecast.Result` (`freeDays`, `freeLowest`) and of `Forecast.Period`
  (`free`): the pure class does the arithmetic, `ForecastService.holds()` only hands over the open private reservations. Without holds the
  free-to-spend figure equals the balance. Nothing is stored.
- **What the page shows**: the lowest expected free-to-spend point (a line under the lowest balance), and the figure at the end of every
  period. No second chart: the balance chart and its table stay the one picture. The overview warning and the notification stay on the
  balance, as the threshold `finances.forecast.warn-below-euros` is defined on it.
- **Age**: the figure rests on the same balances as the forecast, so the age line of the page covers it.
