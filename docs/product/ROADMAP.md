# Roadmap

Milestones in order. Each is a slice that can be used end to end, not a layer. Only the next one
is planned in detail (its issues and its plan issue); later ones stay one line until their turn.
Written and changed in a planning round (skill `plan-product`).

## Done

Accepted by the owner on 2026-11-30, on a running installation with one linked bank account.
`[x]` was checked by hand; `[ ]` was not tried and is accepted on its tests, to be reported as an
issue if it fails in use.

### M0: walking skeleton (plan #13)
An installable, self-updating jar that serves the overview page.
- [x] The build passes and CI is green; every merge with a release label produces a release.
- [x] The service runs from `docs/install.md`, bound to localhost, with a memory cap.
- [x] The overview opens at phone and laptop width.
- [x] The update timer runs nightly and the installed version is the newest release.
- [ ] An actual self-update to a newer release (proven by the next release).
- [ ] An update that fails halfway leaves the old version running (covered by the tests of `update.sh`).

### M1: accounts (plan #14)
Linked bank accounts, manual accounts and CSV import, every balance with its age, backup and restore.
- [x] A bank linked through Enable Banking shows its account, balance and transactions.
- [x] *Sync now* twice in a row adds nothing twice.
- [x] Every balance shows its age.
- [x] The service log holds no IBAN, token or key.
- [ ] Manual accounts, CSV import, backup and restore, stale with the network off, consent expiry.

### M2: free to spend (plan #23)
The after-tax source, the two headline numbers with their build-up, reservations and fixed costs.
- [x] The after-tax source is fetched nightly and on demand; its held-back lines add up.
- [x] *Private free to spend* and *Business available* side by side, each with its age, never summed.
- [x] Repeating payments are proposed as fixed costs.
- [ ] Reservations, confirmed and matched fixed costs, price-change and missing flags.

What the acceptance check found, and what M3 does with it:
- Card payments arrive without a counterparty; the merchant is inside the description. Transfers
  repeat labelled IBAN, BIC and name fields in the description. Some names are cut off. → M3 starts
  with clean counterparties and descriptions (#81).
- The pages are hard to read at a glance: plain-link navigation, the version above the headline
  numbers, a balance-age sentence that is too long. → design pass (#78).
- Two fixed-cost proposals for the same counterparty cannot be told apart. → #74.
- Few fixed costs were proposed. That matches the one account linked so far: the others are on
  accounts not yet added, or business costs that live in the bookkeeping tool.

## M3: where it goes
**Delivers**: a readable dashboard, clean counterparties and descriptions, a searchable transactions
page with notes, categories set by local rules, a review inbox, transfers between own accounts,
splits and CSV export.

Acceptance:
- [ ] Every page has the same navigation and reads well on a phone, light and dark.
- [ ] Card payments show the merchant as counterparty; descriptions show the useful text, and the
      bank's raw text is still reachable.
- [ ] Searching a counterparty and filtering a month and an account finds the right transactions,
      with their sums; a note on a transaction survives a sync.
- [ ] Rules set categories on new and existing transactions; each transaction shows which rule set
      it; a category set by hand is never overwritten.
- [ ] Correcting a category in the review inbox offers a rule, and the inbox shrinks after a few
      corrections.
- [ ] Money moved between two own accounts counts as neither spending nor income.
- [ ] A payment split over three categories adds up to the cent.
- [ ] An export opens in a spreadsheet and its amounts match the transactions page.
- [ ] Categories, rules, notes, splits and transfer pairings survive a backup and restore.

Plan issue: #106

## Later
- M4 Budgets, monthly and yearly review, forecast. Follow-ups waiting for it: #60, #65, #69.
- M5 Wealth: savings goals, investments, debts and interest, net worth, runway. Follow-up: #42.
- M6 Notifications, and money advanced for others. Follow-ups: #43, #55.
- Business costs from the bookkeeping tool: a second small contract, next to the after-tax one, so
  business fixed costs are listed from the tool that already knows them. Needs the tool to offer
  them first.
- Small polish without a milestone yet: #44, #45, #49, #53, #54, #67, #68.
