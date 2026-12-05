# #187: a fake Enable Banking consent in the demo data folder

The demo (`scripts/dev/demo.sh`, #111) now shows the bank pages with data: the link page, a consent page and the overview's
"consent ends" line. Everything is test scope (`src/test/java/finances/dev`), the jar does not change.

## What was decided

- **The existing fake is reused.** `DemoApplication` starts a `finances.sync.FakeEnableBanking`, writes its fictional application id and
  a key generated on every run into the new folder's `secrets/` (`install`), and points `finances.outbound.enable-banking.base-url` at it
  instead of the closed port 9. `--finances.sync.redirect-url` is set too, because `BankLinkService.requireConfigured` refuses without it.
  The sync and the start-up catch-up stay off.
- **`DemoBank.link`** links the demo through `BankLinkService` only (start, complete, attach), after `DemoData.fill`: a bank account takes
  no balance typed in by hand and the fill adds its history that way. The Everyday account is attached, not created, so the set of accounts
  does not change. The savings account stays offered, the multi-currency one unsupported: the consent page shows all three states.
- **The consent ends in ten days**: inside the overview's 14-day warning, outside the 7-day notification (the notifier does not run in the demo).
- **No transactions are synced.** The fixture rows have fixed dates, and their counterparty IBANs would merge counterparties of the demo set.
  The fake answers an empty transaction list and one balance equal to the demo's newest Everyday figure, dated now.
- **Hooks in `FakeEnableBanking`** (all additive, defaults unchanged): `sessionValidUntil`, `authorisationUrl`, `balancesBody`, `lastState`,
  and `transactionsBody` is now public.
- **A click reaches nothing outside this machine** (hard rule 7): the bank's page is `https://127.0.0.1:9/ais/start`, a closed local port.

## Differences from the spec

- The bank list is on `/settings/bank/link?country=NL`; `/settings/bank/link` alone only lists countries. The test checks both, and the
  accessibility test covers both.
- The first account (`min(id)`) is now the bank account, and a bank account has no CSV import page, so the accessibility test takes
  the import page of the first CSV account. No assertion was loosened: the same page is still checked, for an account that has it.

## Left out

- #617: a second, ended consent with Renew. #618: bank-synced transactions. #619: the full link flow in the browser.
