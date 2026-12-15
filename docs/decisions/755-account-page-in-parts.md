# 755: the account page in parts

## Problem
`/accounts/{id}` put everything on one page (plan round 9 measured 9,400 px at 360 px, 81 folded sections): the balance, the chart, the history,
the forms, the cards of the kind, the edit and archive buttons and the whole transaction table.

## Decision
Four pages, tabs of plain links (DESIGN.md *Tabs*, no script), all with `nav('accounts')`:

| Page | Address | Holds |
|---|---|---|
| Overview | `/accounts/{id}` | h1, tabs, notices, `#account-balance` with its age, `a#balance-new` (and *Import* for CSV), the newest 10 transactions with the *delivered* line and *All transactions* (only above 10 rows), then the cards: `#account-bank`, `#account-investment` (figures and flow proposals), `#account-debt` (figures, proposals, folds for dismissed and linked, `p#lender`, `p#terms`), `#account-goals` |
| Transactions | `/accounts/{id}/transactions` | the full table with paging and sorting (`page`, `sort`, `order`) |
| Balances over time | `/accounts/{id}/balances` | `section#balance-new` (open form), the chart, `section#balance-history` (not folded; `#balance-history-older` stays a fold), an investment's `section#account-flows` (form, rejected proposals with *undo*, the flows with their edit links) |
| Settings of this account | `/accounts/{id}/setup` | *Edit*, *Archive* or *Restore* (only *Rename* for a bookkeeping account), and for a debt `section#lender` and `section#terms` (terms list, add terms, change kind) |

- The path is `setup`, not `settings`: `NavigationGuardTest.noCodeOrTemplateLinksToASectionOfTheOldSettingsPage` refuses `/settings#` anywhere
  in `src/main`, and that guard is not loosened.
- `GET /accounts/{id}` with a non-empty `page`, `sort` or `order` answers 302 to `/accounts/{id}/transactions` with the same parameters.
  A bookmark of an old paged address keeps working; the account's own sort and page links now point to `/transactions`.
- A bookkeeping account has three tabs (no *Balances over time*); its `GET /accounts/{id}/balances` answers 302 to `/accounts/{id}`.
- `fragments :: accountTabs(account, current)` is a `div.tabs role="navigation"` with its own `aria-label`, right after the h1; `accountHeader`
  carries the meta line and the archived and bookkeeping notices under it. The fragment reads the `bookkeeping` model attribute that every one of the
  four pages gets from the controller's `header(...)`. `NavigationGuardTest` checks that `accountTabs` is used once in each of the four templates and
  nowhere else.
- The controller has one model builder per page (`overviewPage`, the Transactions GET, `balancesPage`, `setupPage`); the figures are not recomputed
  differently: the same service calls and views fill them, only on the page that now holds them. `TransactionViews.accountNewest` takes the first
  `NEWEST_ROWS = 10` of the first page in the default order and answers whether there are more.
- Where a refusal renders (always status 400, `refusalTop` at the top plus the message next to the form, as before):
  balance and flow forms: Balances over time; flow-proposal answers and debt-link actions: overview (`linkError` is also in the top box now);
  terms, debt kind, lender, archive and restore: Settings of this account. The edit forms (balance, flow, terms) keep rendering theirs on their own page.
- Redirects after success: correcting or removing a balance goes to `/balances#balance-history`; adding, correcting, removing a flow to
  `/balances#account-flows`; a flow-proposal answer (also *undo*, which sits on Balances over time) to `/accounts/{id}#account-investment`;
  terms, debt kind to `/setup#terms`; the lender to `/setup#lender`. Unchanged: adding a balance, restoring and saving the account go to
  `/accounts/{id}`, debt links to `#account-debt`, archiving to `/accounts`. Cancel and back on the balance and flow forms lead to `/balances`,
  on the terms form to `/setup#terms`.
- No POST route, field name, model attribute name of a form, domain rule or figure changed. `AccountViews.updateLink` is untouched: the accounts
  list still links to `/accounts/{id}#balance-new` and `#account-bank`, which exist on the overview (`#balance-new` is now a link-button, one tap from
  the form on Balances over time).
- CSS: the fold rules for `details#balance-new` and `details#balance-history` are gone (neither is a fold); `#balance-history-older` and
  `.account-cards details.details` keep theirs.

## Assumptions
- The *Edit* page (`/accounts/{id}/edit`) keeps its own cancel link to `/accounts/{id}`: the spec lists only the balance, flow and terms forms.
- The investment card on the overview links to *Deposits and withdrawals* (`/balances#account-flows`), so the flows are one tap away.
- The overview's lender line shows the lender's name, or its IBAN when only an IBAN was entered, or that there is none; the terms line says how
  many rows of terms there are. Both lead to Settings of this account.
- Page titles of the three new pages are `<account name>: <tab name>`.

## Existing tests changed (hard rule 3: each reads the same thing on the page that now holds it; no assertion loosened or dropped)
- `AccountsPagesTest`: the tests that read the chart, the balance history, the edit links of balances and flows, the flow form, the terms rows,
  the lender and kind forms from `/accounts/{id}` now read `/balances` or `/setup` (helpers `balancesOf`, `setupOf`):
  `anAccountPageDrawsTheBalanceOverTime...`, `anAccountWithBalancesOfOnlyOneDay...`, `aDebtChartSaysItShowsWhatIsOwed...`,
  `theOwnerAddsAccountsEntersBalances...`, `anAmbiguousAmountIsRefused...`, `aBalanceFromTheFutureIsRefused`, `aBalanceCanBeRemovedFromItsEditPage`,
  `anInvestmentAccountShowsThePutInTheGain...` (figures on the overview, flows and chart on Balances), `aFlowIsCorrectedAndRemoved...`,
  `aTransferToAnInvestmentAccountIsProposed...`, `anAccountThatIsNotAnInvestmentHasNoSecondLine`, `aNewDebtPageAsksForABalanceAndTerms...`,
  `aGeneralLoanShowsItsKindTerms...`, `aPaymentThatDoesNotCoverTheInterest...`, `aRefusedTermsFormIsShownAgain...`,
  `termsAreCorrectedAndRemovedOnTheirOwnPage...`, `anArchivedDebtOffersNoTermsFormAndRefusesTerms`, `aLongBalanceHistoryListsTheNewestOnes...`,
  `anAccountWithoutABalanceShowsNoAmount...`.
- `AccountsPagesTest`, rewritten for the new structure (what they check is the same, where it is now): `theAccountPageLeadsWithTheNewestBalance...`
  (overview has the figure, Balances over time has the chart and the history, which is a `section`, not a fold),
  `aRefusedBalanceOpensTheFormWithItsReasonInside...` becomes `aRefusedBalanceShowsItsReasonInsideTheFormAnd...` (the sections are not
  `details`, so there is nothing to be open; the reason sits in the form's section), `aRefusalOfAFoldedFormIsAlsoShownAtTheTop...` becomes
  `aRefusalIsAlsoShownAtTheTopOfThePageThatHoldsTheForm...` (the box is under the tabs and above the first section of the page that holds the form).
- `DebtLinksPagesTest.theLenderIsSavedShownBack...`: the lender form is read on `/setup`; the overview's line and the redirect to `/setup#lender` are added.
- `PrivateExpensesPagesTest.theAccountOfTheSourceCanBeRenamed...`: *Rename* is read on `/setup` (and is no longer on the overview).
- `TransactionsPagesTest.theTransactionsOfAnAccountArePaged...` and `theTableOfAnAccountPageSortsByAColumn...`: read `/accounts/{id}/transactions`
  and the links to it; the overview showing no pager is asserted.
- `DemoDataTest`: the student loan's pause row, the savings chart are read on `/setup` and `/balances`; the three new pages join the structure check.
- `NavigationGuardTest`: new tests for `accountTabs` (none changed).
- `AccessibilityGuardTest`: the chart left `account.html` for `account-balances.html`, where it is drawn with `namedLineChart` and the name
  `balances.chart.name` (one name for the page; the guard's list of unnamed charts only shrinks, so `account.html` is taken out of `UNNAMED_CHARTS`).
  The self-test line that used `account.html` as the example of a listed page now uses `build-up.html`: the same check on a page that is still listed.
- New: `AccountPartsPagesTest` covers every *Done when* line (order of the overview, at most 10 rows, *All transactions* for 11 and not for 10 or 0,
  tabs and `aria-current`, the bookkeeping account's three tabs and the redirect, the old address redirect, the anchors, the flows, the debt and the
  refusals at the top, the redirects after success).

## Not done here
- The `ui-checker` look at the four pages on the `full`, `empty`, `negative` and `stale` demo scenarios at 360 and 1280 px, and the overview's
  height at 360 px: this session has no browser; the PR says so.
