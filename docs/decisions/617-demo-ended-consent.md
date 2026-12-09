# #617: a second, ended consent with Renew in the demo data folder

Left out of #187. Test scope only (`src/test/java/finances/dev`, the fake in `src/test/java/finances/sync`, two fixtures in
`src/test/resources/enablebanking`).

- **A second consent with the same bank, for the business account.** Example Bank offers business accounts besides personal ones, and the
  demo's business account (`NL94XMPL0000000003`) has no other bank. It has a session of its own: `session-business.json` (psu type business,
  its own uid and identification hash, nothing in common with the personal session).
- **The fake tells the two sessions apart by the code** of `POST /sessions` (`FakeEnableBanking.sessionFor(code, fixture)`, additive: a code
  nobody mapped gets the fixture the fake always gave). The business uids end in `4`, so the fake's "current account" answers (transactions, the
  balance fixture) never reach them; the demo gives the business account its own balance, 12,345.67, the figure the demo already showed.
- **It is linked like the first one** (`BankLinkService.start`, `complete`, `attach` to the existing business account, so its history stays),
  synced once, and then **ended the way a real one ends**: the fake says the session has expired and the next sync marks the consent
  `expired` (the date of the consent is not touched). The personal consent still ends in ten days.
- **What shows.** The consent page says "Consent expired" and offers Renew; the account shows "consent expired" on the overview and the account
  page, with the balance and history it had, dated as of the last good sync (hard rule 9).
- `DemoBank.link` returns both outcomes (`DemoBank.Linked`); the one test that used the outcome of the first consent reads `personal()`.
- A renewal in the browser is #619: `renewedSession` and `sessionFor` already cover the sessions it needs
  (`session-business-renewed.json`: new session id and uid, the same hash).
