# HeadlinePagesTest at any time of day (#581, M7 bundle #555)

- Cause: the test stored one after-tax value `now - 1 day - 60 s` and another `now - 600 s`. The chart takes
  the latest value per local day, so in the first ten minutes after midnight both were on yesterday's
  date: one day of values, no chart.
- Fix (test only): `HeadlinePagesTest.onToday` never goes before the start of today in the clock's zone,
  and `onDay` is that moment moved back whole local days. The setup value, the "mismatched" and the
  "negative" values use `justNow()`, `receive(daysAgo, ...)` uses `onDay`, so the days differ whatever
  the time is.
- Proof: `valuesMeantForDifferentDaysStayOnDifferentDaysAtAnyTimeOfDay` runs both helpers for every
  minute of two days in UTC and in an offset zone, including 00:00 to 00:10, and checks the dates.
- The other page tests that build values from `now` (`AfterTaxPagesTest`, `OverviewPagesTest`, the
  business and private source tests, `StalePagesTest`) show one value or ages in hours, not days of a
  chart, so they do not depend on the date; nothing to change there.
