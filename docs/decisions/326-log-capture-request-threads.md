# Log capture sees the page tests' own request threads (#326, M7 bundle #555)

- Why: after #324/#449 the capture keeps library lines only from the opening thread, so Spring MVC and
  Tomcat lines written on the request threads of a page test were no longer checked for amounts, IBANs
  and names. Owner decision (planning round 5): recognise the test's own request threads, and check that
  a line is there.
- `LogCapture.open(ApplicationContext)` also keeps library lines at INFO and above from the request
  threads of that context's own Tomcat. Level stays INFO and above, as in #449: production logs nothing
  below it and hashes in DEBUG lines match short forbidden tokens by chance.
- Recognising the threads: Tomcat numbers its connectors per JVM and names the pool's threads
  `http-nio-<address>-auto-<n>-exec-<m>`. The prefix is read from the pool's thread factory (one thread
  is made and never started), not rebuilt from the connector's name, because Tomcat spells that name
  differently once the port is bound (measured: the name had the port, the threads did not). A cached
  context from an earlier class has another `auto-<n>`, so its threads never match. A context without
  Tomcat, or `open()`, matches none.
- The four page tests (`Forecast`, `Runway`, `MonthlyReview`, `YearlyReview`) open with the context and
  request `/accounts/abc`, which makes Spring log a WARN on the request thread; each asserts that line
  is in the capture, so a capture that stops seeing request threads fails instead of passing empty.
- `LogCaptureTest` covers: a library WARN of an own request thread is kept and its DEBUG is not; other
  servers' threads (`auto-70` against `auto-7`) and other test threads are not; no server matches
  nothing; the prefix is the thread name without its number.
- Left out: `AdvancesPagesTest` (it already expects its own `finances.*` lines).
