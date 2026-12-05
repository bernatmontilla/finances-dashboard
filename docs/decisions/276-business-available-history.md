# 276: Business available over time

The business build-up page (`/build-up/business`) draws Business available (the after-tax amount minus the open business reservations) over
time. The owner chose to store a snapshot per day from now on (option 1 on the issue); nothing is rebuilt for a past day, because what a closed,
paid or edited reservation held then is not stored anywhere.

## The table

`V53__business_available_day.sql`: `day` (a local date, primary key), `available_cents`, `reserved_cents`, `stale`, `recorded_at` (UTC). It is
derived data, not owner-entered, so it is not in the data export (like `notification_episodes`); it is in a backup, which is the whole database
file, and an older backup restores with the table empty. Not pruned (about one row a day).

## What is stored and when

`BusinessAvailableHistory.record()` takes the headline's figure as it is (`HeadlineService`: `total`, `reserved`, `isStale()`); no second
definition and no arithmetic. It writes only the row of today (`on conflict(day) do update ... where day = today`), so a later recording on the
same day replaces it and a row of another day is never touched, also not after the clock moves back. A hidden figure (no source, no value yet,
too large) stores nothing and keeps an earlier row of the day: unknown is not zero. A stale reading replaces a stale row but never a good
one (`... and (stale = 1 or excluded.stale = 0)`), so a failed source later in the day does not turn a good day into a break in the line.

It runs: in the daily run after the fetches are idle and before the checks, at start-up (only when the daily run is on), after *Sync now* (in
`SyncNowCheck`, after the same wait) and after each successful reservation change in `ReservationsController`. Never on a GET. Each caller
catches a failure and logs only the exception class (hard rule 11). `SyncScheduler` and `SyncNowCheck` get the service through a setter
(`@Autowired(required = false)`), so the many test constructors stay as they are.

## The chart

One line, drawn with `LineChart.of(BalanceSeries.of(values, end, 1), false)`. A day without a row is a break (a gap of more than one day splits the
line); a stale row is left out of the series, so it is a break too, and the line ends on the newest row that was not stale instead of being carried
on. The page names the first recorded day and says that earlier days are not known and not guessed. The reserved amount is stored but not drawn:
the shared two-line chart is captioned "gross balance". One day carries the line to the next day (the limit is 1), so "a break" means two lines,
not an empty day inside one line.

## Left out

Reserved amount on the chart (#598), history in the data export (#599), recording after a payment-link close (#600), a Private free to spend history (#601).

## Own review (ui-checker, reviewer)

The break days of the shared chart are not rows of the Details table and the last point of a step line ends as a vertical stroke: both are how
`LineChart` already behaves for the after-tax chart and were left alone. The note under the chart no longer repeats the caption's gap sentence.
