# 407: a sent notification in the demo data

Settings → Notifications in the demo showed "No notification channel is configured", so the channel state, the age badge and
*Last ten sent* were never seen by the ui-checker or the owner.

- `DemoApplication` starts a `FakeNtfy` (test scope, 127.0.0.1) next to `FakeAfterTaxSource` and passes its address as
  `--finances.outbound.ntfy.url`. It is closed on the failure path and in the shutdown hook. If the application itself fails to
  start, both fakes are closed.
- `DemoData.fill` ends with `NotificationService.sendTest()`, through the service, never SQL. The TEST kind has no facts in its
  message, so nothing has to be kept fictional. With no channel configured it returns `NOT_CONFIGURED` and stores nothing.
- No click base URL and no token file: the page shows "plain http" and "No token file", which is honest for a local fake.
- *Send a test* in the running demo posts to the same local fake (hard rule 7).
- Left out: a failed newest attempt (it would compete with the "sent" state on the same page); a sent message of a #319 kind.
