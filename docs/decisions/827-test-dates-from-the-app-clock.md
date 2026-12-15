# 827: test dates come from the app's clock

**Problem.** Several page tests had a private `shortDate` helper that decided with `LocalDate.now()` whether a date shows its year, while the page decides with `accounts.today()`. Two separate reads of "now" (one of them taken when the test class loads) can fall on different sides of New Year or midnight, and the build goes red for a reason unrelated to the change (#734, #773).

**Decision.**
- One shared helper, `finances.testing.ShownDates.shortDate(date, today)`. It takes `today` as a parameter and has no clock. Every caller passes the app's today (`accounts.today()` or `LocalDate.now(clock)`).
- It builds the text itself and does not call `DateText` (package-private in `finances.web`, so `finances.dev` could not use it anyway, and the expectation stays independent of the code under test).
- The four private copies (`TransfersPagesTest`, `DemoDataTest`, `ReservationsPagesTest`, `ReviewPagesTest`) are gone; `BusinessFixedCostsPagesTest` no longer passes its class-load-time `TODAY` as today.
- `DateTextTest` proves the agreement at 31 December 23:30 and 1 January 00:30 in Europe/Amsterdam (the second moment is still 31 December in UTC). It is a unit test with a fixed `Clock`, not a page at a fixed clock: that would need a `Clock` bean override and a new Spring context per class, and every page date goes through `DateText` (guarded by `DesignGuardTest`, #736).

**Not done here.** Other plain `LocalDate.now()` uses in tests (#828) and a guard test that refuses them (#829). No assertion was changed or weakened.
