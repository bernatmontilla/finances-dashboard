# 467: the weekly digest in the demo data

Part of the demo bundle #556. The demo set had one sent message, the Settings test message; the digest of #322 could not be seen.

- `DemoData.fill()` ends with `WeeklyDigestNotifier.check()`, the same call the scheduler makes. The scheduler is off in the demo (`finances.sync.enabled=false`), so the
  check is made by hand, once, after everything the digest counts exists (inbox rows, a transfer proposal, fixed-cost proposals). It goes through the service: the
  event is stored in `notification_sent` as `weekly_digest:<ISO week>`, the fake ntfy receives it, and Settings lists it under *Last ten sent*.
- The text is the one the real counts give, with no amount or name (a digest carries none).
- Changed with the spec, not loosened: `DemoDataTest` expected exactly one request to the fake ntfy (the test message); it now expects exactly two, the test message and
  the digest, and says which kinds were attempted.
