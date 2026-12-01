# 324: log-capturing tests capture the code's own log

## The failure

The release of #301 failed in `TransferServiceTest.theHandActionsLogNoAmountIbanOrName` (the "777" line) while CI on the
same commit passed. Eighteen tests that check hard rule 11 attached a `ListAppender` to the **root** logger, set it to
DEBUG, and read every event of every thread.

## Cause (observed, not assumed)

Surefire has no parallel configuration, so the tests do not run at the same time: during a full `verify` (1,967 tests) the
capture was always opened by the thread `main`. The foreign events came from other threads in the same JVM, alive from
earlier test classes. I recorded thread and logger name of every event that the new filter rejected while a capture was
open, in one full local build: 1,947 events, none from a thread of the test itself:

| Thread | Logger | Events |
|---|---|---|
| `http-nio-*-exec-*` (Tomcat of a cached `@SpringBootTest` context) | `org.springframework.jdbc.core.JdbcTemplate`, `...DataSourceUtils`, `DispatcherServlet` and others | about 1,550 |
| `private-expenses-fetch`, `after-tax-fetch` (the services' own fetch threads) | `JdbcTemplate`, `DataSourceTransactionManager`, `DataSourceUtils`, `TransactionTemplate` | about 330 |
| `HTTP-Dispatcher`, `fake-after-tax`, `fake-private-expenses` (fake servers) | `com.sun.net.httpserver` | about 70 |

The Spring JDBC DEBUG lines contain statement text and bound values, so one of them can contain "777" by chance. The
application does not log at DEBUG in use: a flaky test, not a leak.

## The fix

`src/test/java/finances/LogCapture.java` is a `ListAppender` (so `log.list` and every assertion stay as they were) that
keeps an event when it was logged

- on the thread that opened the capture, from any logger (the tests that check the transaction manager's rollback keep
  working), or
- from `finances` or `finances.*`, on any thread (the request, fetch and sync threads of the application).

Neither rule can fail by chance: a `finances.*` line from any thread that holds an amount, IBAN or name is a real leak.
`append` runs on the logging thread, so the thread is compared by identity, not by name. `close()` detaches the appender
and restores the root level, also when the body throws. A test uses `LogCapture log = LogCapture.open(); try (log) {...}`
so that `log` is still in scope for the assertions after the block.

Only the thread filter alone would have made the page and fetch tests pass while capturing nothing (loosening); only
`finances.*` alone would have dropped the transaction manager's rollback line that `TransactionServiceTest` checks.

## What changed and what did not

- The 18 root captures use `LogCapture`; their assertion lines are unchanged (hard rule 3). Only the lines that set the
  capture up and tear it down changed.
- `LogCaptureTest` has the cases of the spec and a guard: no test file other than `LogCapture.java` may contain the root
  logger's name constant.
- Nothing under `src/main` changed; what the application logs is the same.
- No new dependency.

## Accepted difference

Library log lines (Spring MVC, Tomcat, the JDK `HttpClient`) on a thread other than the test's own are no longer checked,
because they cannot be told apart from the same libraries working for other cached contexts. #326 holds the idea of
checking them again for the page tests' own request threads. The stricter part of the rule (the application's own
loggers, on any thread) is unchanged.

The four page tests (`ForecastPagesTest`, `RunwayPagesTest`, `MonthlyReviewPagesTest`, `YearlyReviewPagesTest`) are the ones
that lose the most: `finances.web` has no log calls, so on a plain GET their capture is close to empty and their
`doesNotContain` checks pass almost trivially (they have no "the log was captured" check). The own review (reviewer and
risk-checker) suggested keeping library events of level INFO and above from any thread as well; it was not done here
because a leftover thread's INFO line can still hold a forbidden string by chance, which is what this issue removes, and
the spec leaves this coverage to #326, which now names that option.
