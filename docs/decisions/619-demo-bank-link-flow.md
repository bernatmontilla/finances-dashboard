# #619: walk the full bank link flow in the demo

Left out of #187, where the bank's page was a closed local port. Test scope only (`src/test/java/finances/dev`, the fake in
`src/test/java/finances/sync`).

- **The bank's own page is `DemoBankPage`**, started by `DemoApplication` on its own port on 127.0.0.1 and given to the fake as the address
  of the authorisation. "Link a bank" and "Renew" lead the browser to it. It asks which accounts are shared (personal or business), and
  Approve or Deny sends the browser back to the callback the application asked for (`redirect_url` of the last authorisation) with that
  authorisation's `state` and a code (or `error=access_denied`). It loads nothing from another host, has no script, and says in words that
  it is fictional and cannot start a payment (hard rules 6 and 7).
- **It is https**, because the application follows only an https address for the bank's page (`BankLinkService.authorisationAddress`, which
  stays as it is: a production check is not loosened for a demo). The certificate is made for the run by the JDK's own `keytool` in a
  temporary folder that is deleted on exit, for `127.0.0.1` only; no dependency. **A browser warns about it once**: that is the one thing to
  click through. The test trusts only that certificate.
- **Which session a code gives.** The two consents of the demo (#617) are told apart by the code: `fictional-code` is the personal
  accounts, `fictional-code-business` the business account. `FakeEnableBanking.sessionFor(code, fixtures…)` answers the first name the first
  time and the later names after it, so the setup gets `session-authorized` / `session-business` and the browser gets the renewed sessions
  (new session id and uids, the same identification hashes: the accounts are matched by hash and move to the new consent, which is what a
  renewal is). Linking the bank again and sharing the personal accounts is therefore a renewal of the personal consent.
- **A consent made in the browser lasts as long as the application asked for** (`followRequestedValidity`), like a bank's; the setup's own
  personal consent still ends in ten days (#187) and the business one has ended (#617).
- **A fresh installation (`empty` scenario) can walk it too**: `DemoBank.prepare` gives the fake its sessions, balances and page, and the
  accounts are offered on the new consent for the owner to confirm.
- `DemoBank.link(context, bank)` keeps its closed-port address for the tests that have no page; the demo passes the page's address.
- Tests: `DemoBankFlowTest` walks Renew → page → Approve → callback → consent page, Deny, and a renewal of the personal consent, in an
  application of its own (the walk changes the consents the other demo tests read); `DemoScenarioTest` checks the link start of a fresh
  installation leads to this page and not to another host.
