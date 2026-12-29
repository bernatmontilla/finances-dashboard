# Gotchas

Things that cost a session time once. One line each, grouped by area, read only the part about
what you are changing. Add a line when you hit a new one (in the same PR). When the same gotcha
bites twice, turn it into a guard test that scans the code or the docs and names file and line, and
mention the test here.

## Money and bank data

- A bank's "balance" comes in several types (booked, available, expected); store which one, and
  show the booked one unless a spec says otherwise.
- The same transaction can arrive first as pending and later as booked with another reference.
- SQLite allows one writer: keep write transactions short, and never hold one across an HTTP call.

- Transactions are stored only through `TransactionService.deliver` (#8); it never writes the owner's
  note, so a new hand-entered field goes in its own table, not in `transactions`.
- CSV import (#9) reads a file with its own decimal separator and hands the amount to `Money.parse`; a
  row that cannot be read is refused with a reason and the row number, never repaired. An export in
  Windows-1252 must not sit in `src/test/resources` (the guard tests read every file there as UTF-8):
  build such bytes in `CsvFixtures`. A `>` inside a Thymeleaf attribute breaks the text guard: write `gt`.
- A pending item that the bank books under another date **and gives no reference for the booked one** is
  stored twice: without a reference the fingerprint includes the booking date. With a reference the booked
  one takes over the matching pending row (same amount, counterparty, description, at most 7 days earlier):
  `docs/decisions/8-transactions-store.md`, `10-bank-sync.md`.
- A bank may use one `entry_reference` for several transactions: only the first keeps it in `reference`, another is stored without and is
  found by its fingerprint (`TransactionService.isAnotherTransaction`, `docs/decisions/code-review-2026-12-bugs.md`). Never read `reference` as
  "every transaction the bank gave one".
- Only the bank sync deletes a transaction, and only a pending one of source bank that a complete fetch did not
  report (`TransactionService.deliverFromBank`); never call it after a failed or partial fetch.

- Backup and restore: `VACUUM INTO` is the consistent snapshot while the app writes (never copy `finances.db`
  while it runs: the WAL file holds committed data). A restore replaces the file, so every open connection
  must be closed first: all connections come from `GatedDataSource`; a new place that opens SQLite on its
  own must take the gate too (`docs/decisions/12-backup-and-restore.md`).
- `GatedDataSource` keeps a few connections open and hands them out again (`docs/decisions/faster-pages.md`): what a use leaves on a
  connection (a `pragma`, a temporary table) is there for the next one, so set it back yourself; a transaction and open statements are ended for you.
- One currency per installation (`docs/decisions/main-currency.md`): make an amount with `Money.ofCents`, never `Money.eur` (that is for tests), and name `currency` in every
  insert, because the column's default is `EUR` and a trigger refuses it in an installation in dollars. A new table with a `currency` column needs the two triggers of
  `V70__main_currency.sql` and a line in `RegionalService.HOLDERS`; no `check (currency = 'EUR')`. A test that changes `Regional` puts it back.
- One language per installation (`docs/decisions/languages.md`): a new or changed text goes in all three messages files. In a text with a placeholder write an apostrophe twice, in one
  without write it once. A decimal that is shown goes through `Regional.language().decimalText`, a date through `DateText`; a file never does.
- `VisitMemory.once(...)` answers a repeated question once while a page is made (`docs/decisions/visit-memory.md`): put every value the answer
  depends on in the question, and hand a copy to a caller who may change the answer. It is on for a GET only, so a test that calls a service itself never sees it.
- Reading speed: `raw` makes a row of `transactions` wide, so a full read is slow. "First or last per account" is one `order by booking_date limit 1`
  per account (`TransactionService.firstBooked`), never `min`/`max` with `group by`; an `or` with a condition on a joined table reads every row.
- Anything that holds the owner's data while it travels (an upload, a snapshot) goes in `<data>/tmp/`
  (`DataFolder.SCRATCH_FOLDER`), never in the system temporary folder.

- Private expenses (#117): the `bookkeeping` source is one read-only account (only its name can be changed, `AccountService.renameBookkeeping`, #174; `AccountService.bookkeepingAccount()`) that `AccountService.list` leaves out, so
  it is in no headline, group, freshness list or fixed cost; a page that names or filters transactions uses `AccountService.everyAccount()`, and a new sum of
  spending must add `t.no_longer_reported_at is null` (a removed expense is kept, not counted) and must not read a bookkeeping row as income (a refund is stored
  positive). Expenses are stored only by `TransactionService.deliverFromBookkeeping` (one transaction, the removal guard inside it); never delete one. The
  `source` CHECK was widened without copying a row (`V20__BookkeepingSource`, Java: `writable_schema`, rolled back unless it changed exactly two tables): a
  further change of such a CHECK needs the same care, and a Java migration is not seen by `BackupService.newestKnownMigration` (it reads `*.sql`), so the newest
  migration stays an SQL one. The answer is read as a token stream: Jackson 3's `readTree(parser)` fails on trailing tokens unless
  `FAIL_ON_TRAILING_TOKENS` is off, and leaves no current token (`docs/decisions/117-private-expenses.md`).
  An expense with a `counterparty_iban` that is one of the owner's own IBANs (an account's, archived and shared ones too, or an own-IBAN entry of either scope) is a
  one-sided transfer (`is_transfer = 1`, `transfer_with` null) whatever its sign and scope, recognised by `TransferService.recognise()`; every other one is also income
  of the built-in source "Paid by the business" (#296). A bookkeeping row is never one side of a pair: `row()`/`pairable()` treat it as `foreign` and the `others` pass
  skips it, so a private incoming bank row stays income. Keep `stored()`, `candidates()`, `pairByHand` and `NO_EVIDENCE` refusing it (`docs/decisions/296-business-paid-income.md`).

- Kinds of shop (`ShopKinds`, `docs/decisions/suggest-new-shops.md`): the counterparties *Corner Grocery*, *Example Gym*, *Example Insurance*, *Example Energy* and
  *Example Telecom* are recognised, so a test that needs a payee without a suggestion uses *Example Landlord*. `shops/brands.txt` is generated: never add a name to it.
- A category in `transactions.rule_category_id` with a null `rule_id` was filed automatically (`docs/decisions/file-familiar-payments.md`): a new write that
  empties `rule_id` alone would turn a rule's result into that, so always write or empty the two together.

## Enable Banking (documented, not yet tried against a real account: `docs/decisions/6-enable-banking.md`)

- Restricted mode (own accounts, free) returns only the accounts linked in the Control Panel; any
  other account is stripped and the result is an **empty list**, not an error. Whitelist first.
- The Terms limit production use to personal use; business accounts are only tolerated as
  "evaluation" and can be switched off with notice.
- Renewing a consent gives a new session id **and new account `uid`s**; match accounts by
  `identification_hash` (or IBAN), never by `uid`.
- Full history is available only about an hour after the authorisation, then often 90 days:
  run the first sync inside the link flow with `strategy=longest`.
- `entry_reference` is unique per account, often only on booked items, sometimes missing or
  duplicated; pending items usually have none. `transaction_id` is never an identity.
- Decide the balance by `balance_type` (`CLBD` = booked), never by its `name`: the reference's own
  example labels a `CLAV` balance "Booked balance".
- Amounts are unsigned decimal **strings**; the direction is `credit_debit_indicator`. Currency
  `XXX` means multi-currency or unknown: not supported.
- A scheduled fetch (no PSU headers) is a "background" fetch: many banks allow about 4 a day per
  account; 429 `ASPSP_RATE_LIMIT_EXCEEDED` means wait six hours. PSU headers are all-or-none for the
  headers the bank lists, else 422 `PSU_HEADER_NOT_PROVIDED`.
- Base logic on the `error` text code, not the HTTP status (a 401 has several causes); an empty
  transactions page can still carry a `continuation_key`, and the other parameters must stay equal.
- `POST /sessions` returns account details only once; store IBAN, name and currency then.
- The bank list returns logo URLs on another host; never load them in a page (hard rule 7).
- A user's address behind a reverse proxy is the proxy's (loopback): `Psu-Ip-Address` is left out for loopback, link-local and unspecified addresses, and a bank that requires it then gets a background fetch (`BankViews.personsAddress`, #39).
- Secrets are files in `<data>/secrets/` (application id, key, one session file per consent), never in the
  database or a backup. A consent row without its session file means "restored on another machine": it is
  treated as expired. A new secret file goes in the table of `docs/install.md`.
- A sync fetches everything first and stores in one short transaction: never a database transaction open
  during a request to the bank, never a partly stored fetch. A transaction that cannot be read fails the whole
  fetch (otherwise a pending row that was not delivered would be removed).
- The Enable Banking `state` of a link attempt is kept in memory only: a restart in the middle of a link
  abandons it (nothing was stored). The callback is the one GET that stores something.
- Inbox start date (#309): the inbox and its counts use `TransactionService.INBOX_LISTED_WHERE`; the remembered-rule writes and "would also catch N" keep `REVIEW_INBOX_WHERE` (rules apply to old rows). The migration default follows the **real** clock (first day of the previous month), not a test `Clock`: a test with fixed past booking dates must set `review_inbox_start.start_date` in its setup, or it starts failing as time passes (`docs/decisions/309-inbox-start-date.md`).
- History clean-up (#311): the old-row where is `TransactionService.OLDER_UNCATEGORISED_WHERE` (+ `is_transfer = 0`); the group key is computed in SQL (`CategoryService.OLDER_KEY`) and posted back, so a group write and the list always agree. A write over a group must stay one `insert ... select` over that where, never a list of ids from the page; the ticked ids of the row page (#418) may only narrow that where (`docs/decisions/311-history-clean-up.md`, `docs/decisions/418-history-clean-up-several.md`).
- A migration changes "database version" in two existing tests (`SettingsBackupPagesTest`, `BackupServiceTest`);
  update the number there when you add one.

- Staleness (#11): the rules are `finances.money.Freshness`, the facts come from `finances.sync.FreshnessService`; never decide "stale" in a
  template or a view. A new place that shows a balance shows its age and the `stale` fragment. The overview's line at the top counts the
  accounts of `accounts.list(false)` only (archived ones are not marked). A test that depends on "now" builds its data from the clock.

- After-tax source (#18): the request is `finances.outbound.AfterTaxClient` only; the whole exchange (headers and body) has the 10 s cap
  because `HttpRequest.timeout` stops at the headers: the body is read on a second thread that is cut off by closing the stream. A fetch
  runs on its own thread and flag, never under `BankSyncService`'s lock. A message containing an apostrophe is HTML-escaped in a page, so
  a test that looks for the text of a message must avoid it.

- Headline numbers (#19): the definitions of Private free to spend and Business available are `finances.money.BuildUp` only; a page, a
  template or a view never adds, subtracts or compares amounts. The after-tax "current" value is picked by the `as_of` instant, never by
  the receipt order or by SQL text order. A record that has a method `isX()` and a component `x` shows the boolean to a template reading
  `.x`: name the method `hasX()`.
  *Yours in total* (#631) is `BuildUp.yoursInTotal` and shown only on the overview, folded; no other code adds the two numbers (`docs/decisions/631-yours-in-total.md`).
  Daily history of a headline number (#276, #601): `finances.sync.DailyHistory` is the one implementation (`BusinessAvailableHistory`, `PrivateFreeToSpendHistory` only name the table and the headline result); a new write that changes either number calls both `record()`s (`docs/decisions/601-private-free-history.md`).
- Reservations (#20): "reserved so far" is never stored, it is `finances.money.Reserving` from an anchor (day plus amount); only
  `ReservationService` writes `reservation` and works out what a reservation stands at today, so a view never adds amounts. Anything that
  changes a reservation's amount or due date must re-anchor (`docs/decisions/20-reservations.md`).
- A reservation closed against a payment (#51) links only a **booked** transaction (a bank sync deletes pending rows); a closed one is never
  removed, reopen it first (`docs/decisions/51-close-against-transaction.md`).
  Its payment is changed or unlinked on `/reservations/{id}/link` without reopening: `ReservationService.changePayment` writes only `transaction_id` and never reads the next round (`docs/decisions/53-change-payment-of-closed.md`).

- The paid amount for next year's round (#60): the close page has two checkboxes (`usePaid`, `usePaidShared`) swapped by CSS `:has()`; the server picks the one that
  counts with `ReservationService.closesAnother`, never the browser (`docs/decisions/60-paid-amount-next-round.md`).

- Debt terms (#125): `debt` and `debt_terms` are written only by `DebtService`; the calculation is `finances.money.DebtSchedule` only (one step per month-end, interest `(balance * rate_thousandths + 600000) / 1200000`, half up; the rate is thousandths of a percent), and a page or view never adds amounts. A balance from the lender restarts the calculation, and every debt figure names the balance it starts from and shows its stale mark. A new sum or list over the `account` kind must know the terms are in their own tables. The monthly payment is `monthly_amount_cents`: `GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope` refuses any Java string (SQL, model attribute, CSV column) that contains "payment" (`docs/decisions/125-debt-terms.md`). Payments linked to transactions (#287): `debt_lender`, `debt_link` and `debt_link_rejection` are written only by `DebtService` from the owner's forms; the schedule takes `DebtSchedule.Paid` links (a month with a link takes what was paid after the balance it runs from, any other month the terms), suggestions are worked out when a page is read and never stored, the account page and `NetWorthService.debtItem` pass the same links, and net worth keeps the lender's balance (`docs/decisions/287-debt-links.md`).

- Fixed costs (#21): when a charge falls is `finances.money.ChargeSchedule` only (counted from `first_due`, never chained); only
  `FixedCostService` writes `fixed_cost` and `fixed_cost_paid`, and a tick is per month so edits never lose it. A Thymeleaf `th:each`
  and `th:replace` on one element do not combine (the replace wins): wrap the fragment in a `th:block th:each`
  (`docs/decisions/21-fixed-costs.md`).
- Fixed costs matched to payments (#63): a link (`fixed_cost_match`) is written only by `FixedCostService.matchPayments`, never from a GET, keyed
  by the month of the *expected* date, and never moved by matching (only `update` drops the earlier-month links that no longer fit a changed counterparty, account or scope, #184); a hand tick beats a link and an untick of a matched month (`fixed_cost_unpaid`) beats it
  again, so never delete either from a sync or an import (`docs/decisions/63-fixed-costs-matched.md`). Matching covers every occurrence from
  `first_due` up to next month (#69), with one transactions read per fixed cost (`chargesBetween`); keep it one read, it runs after every sync.
  A booked, unlinked charge of the counterparty in an occurrence's window (any amount, window begun, newest wins; divided by closest amount when two
  fixed costs share the counterparty: `FixedCostService.settling`, the one rule) marks the month paid on read, in
  `standing` only (#384): never store it as a link, and the owner's untick of such a month writes `fixed_cost_unpaid` so it stays to come
  (`docs/decisions/384-arrived-charge-counts-as-paid.md`).

- Fixed costs page (#727): a row of `fixed-costs.html` is one link and holds no form; every action is on `fixed-cost.html` (`/fixed-costs/{id}`), whose forms post `from=page` so `FixedCostsController.act` comes back to that page. Proposals are on `/fixed-costs/proposals`. A new action of a fixed cost goes into `fixedCostActions` (`docs/decisions/727-plan-fixed-costs.md`).

- To do tabs (#743): a card of *Transfers*, *Fixed costs* or *Income* posts the route that already existed plus `from=todo`; only the success redirect differs (`/review/<tab>`), a refusal is shown on the same tab with status 400 (#760: the tab model is `ToDoTabs`, used by `ReviewController` and the three controllers). The fixed costs groups come from `FixedCostGroups` (list, cost page and tab), not from the controller. A hidden field with a literal `value=` fails the template text guard: write `th:value="'todo'"` (`docs/decisions/743-answer-in-to-do.md`).

- Fixed cost flags (#22): a price change and a missing charge are worked out on read (`FixedCostService.flags`), never stored; what the owner
  answers (`fixed_cost_skipped`, `fixed_cost_price_kept`, ticks, unticks) is stored and never deleted by a sync or matching. Which transactions
  are a counterparty's is `windowCharges` only (a transaction is the cost's when its delivered or, once derived, its clean IBAN, else name, is the
  cost's: the owner entered delivered values, #112); the tolerance is `ReservationService.amountClose`; the stale map of the fixed costs page and the
  overview includes archived accounts (`FixedCostViews.staleOfAll`) but the overview's top line does not (`docs/decisions/22-fixed-cost-flags.md`).

- Fixed cost proposals (#71): the rule is `RepeatingCharges` (pure, no database) and only `FixedCostProposalService` writes `fixed_cost_proposal`
  and `fixed_cost_rejection`; proposals are derived data (replaced by `detect()`, ids kept by `group_key`), a rejection is the owner's and only
  its undo deletes it, so never delete it from a sync, an import or a migration. Dates and amounts use `FixedCostService.MATCH_DAYS` and
  `ReservationService.amountClose`, no second threshold. `detect()` reads outside any write transaction and runs after `matchPayments()`, in
  its own try (`docs/decisions/71-fixed-cost-proposals.md`). A kept price stores its amount (`fixed_cost_price_kept.amount_cents`).
  Detection groups on the clean IBAN, else the clean name (delivered while `clean_version` is null, #112); a fixed cost or a rejection hides a
  group when it matches any delivered or clean name of its charges or its IBAN, so old rejections keep working (`docs/decisions/112-fixed-costs-clean-counterparty.md`).

- Fixed costs by hand (#68, #67, #183, #387, #133): a link the owner chose (`fixed_cost_match.chosen_by_hand = 1`, `FixedCostService.choosePayment`) is
  never dropped by `update` (only matching-made links are) and choosing is the owner's last word on the month: it deletes that month's tick, untick
  and skip. Next month's early tick is the ordinary `fixed_cost_paid` row of next month (`tickNext`); `nextMonths` only reads. The history
  (`FixedCostService.history`) uses the order of rules of `standing` and one `chargesBetween` read per fixed cost: keep it in step with `standing`,
  and never list a month whose window closed before the fixed cost was entered unless something is stored for it. A fixed cost's category is
  written by the owner's save only, also in bulk (`acceptCategoryProposals` refuses the whole confirmation when a proposal changed). A charge
  the owner excluded from proposals (`fixed_cost_proposal_exclusion`) is skipped by `FixedCostProposalService.read` and deleted only by
  `includeAgain` (`docs/decisions/68-choose-fixed-cost-payment.md`, `67-tick-next-month-early.md`, `183-fixed-cost-history.md`,
  `387-bulk-fixed-cost-categories.md`, `133-exclude-proposal-charges.md`). A new file at the end of the data export zip changes four tests that
  pin its length and the "Nth to last" positions in `DataExportTest`.

- Income proposals (#167): the same rule as fixed cost proposals (`RepeatingCharges`, positive cents; no second threshold). Only `IncomeProposalService` writes
  `income_proposal`, `income_proposal_charge` and `income_rejection`; proposals are derived data, a rejection is the owner's and only its undo deletes it. The payer
  is grouped on the delivered IBAN, else the delivered name (as `IncomeAttribution` matches it), never the `clean_*` columns, and rows with an `income_choice` are left out
  (`docs/decisions/167-income-proposals.md`), and so are rows with a split or a category (`IncomeService.CATEGORISED`: rule 1 of #120, a refund; #677, `docs/decisions/677-income-proposals-skip-categorised.md`).
  Detection runs after a sync, an import and `FixedCostCatchUp.afterChange()` (restore, undo, start-up, daily run), last of its steps (#527); the open ones are a line of the overview's Needs you card (#529).
  A payer with no rhythm is an irregular proposal (#530, `IrregularIncome`: 3 of the last 12 months, still paying, median monthly total); `rhythm` and `first_due` are null for it, so a reader of `IncomeProposal` checks `kind` first (`docs/decisions/530-irregular-income-proposals.md`).

- Clean transaction fields (#81): `clean_*` on `transactions` is derived data, written only by `TransactionService.storeOne` and `CleaningService` and never part of
  the identity; show a transaction through `Transaction.shownCounterparty()`/`shownDescription()`. Change a pattern in `CleanText` and raise `CleanText.VERSION`, so every row
  is derived again (`docs/decisions/81-clean-counterparty.md`).

- Setup list on Today: `FirstSetup.steps(Facts)` is worked out on every render, so a new step must be cheap to read and must be able to stay done
  (one confirmed fixed cost is enough), or the list comes back months later. An empty database has no `#needs-you` section on Today, only `#setup`.
- Cut-off counterparty names (#113): `CleaningService.repairTruncated()` (run at the end of `rederive()`) sets `clean_counterparty` to the one longer name seen for the same
  clean IBAN, decided by the pure `TruncatedNames`; it starts from `CleanText.derive` again, never from the stored name, so a repair never feeds itself and is undone when its
  evidence goes. Its only side effect outside `clean_counterparty` is `rules_checked = 0` on a row without a "no category" mark (#143, widened by #271; `docs/decisions/113-truncated-counterparty-names.md`).
- Transaction search (#84): the filter is `TransactionFilter` and its `where` is `TransactionService.where` only, shared by the page and the
  totals, values always bound; a new filter goes there and gets a line in `TransactionSearchTest`'s index test if it can use one. Totals add
  booked rows only (a pending row can vanish). A filter that cannot be read shows its error and no list: never fall back to "no filter".
  A link that keeps the filters is `TransactionViews.href`, never hand-built in a template. `LIKE` folds ASCII only, so the search compares the folded phrase with `transactions.search_text` (#135, `SearchText`): a text column that is written anywhere sets it back to null by a trigger and `TransactionService.deriveSearchText` fills it before a search; add a new searched text to the trigger and to `forRow`.
  The phrase also reaches the counterparty IBAN, but only when it reads as the start of one (`TransactionFilter.ibanPhrase`, #136). Several accounts are
  `account=1,2` in one parameter (`accountIds`); the rows of an income source (#248) are worked out by `IncomeService.rowsOfSource` (the attribution is Java,
  not SQL) and held in the filter as ids, bound as one JSON list; *Other income* (#671, `?income=other`) is `IncomeService.otherIncomeRows` in the same way
  (`IncomeRows.OTHER`, source id 0, which no source has), so its rows are exactly the income page's *Other income* and a new place that lists them goes through it. A row link on `/transactions` carries `?back=<the query of the list>` (#137): read it
  only through `TransactionViews.listContext`, which rebuilds the address from known parts. Choosing several rows (#262) is a mode of the page
  (`select=1`), not a filter, and writes only through `CategoryService.setHandForRows`. A counterparty name completed by the repair or the fill (#201) has no
  stored mark: `Transaction.nameCompleted()` compares the clean name with the pure derivation (#202).
- Transactions list (#726): `/transactions?month=YYYY-MM` is a redirect that fills `from`/`to`, never a filter of its own, so a new link or form that keeps the filters needs no `month`; the select reads the month back from `from`/`to` (`TransactionViews.card`). A row of `transactionsTable` holds no `details` (the text is cut by CSS, whole in the `title`), and an age badge (`details`) must not sit in a `<p>`: the parser closes the paragraph (`docs/decisions/726-transactions-and-accounts-lists.md`).
- Categories (#88): categories, rules and a category the owner chose (`transaction_category`) are written only by `CategoryService`, never by a delivery, an
  import, a sync or a migration; what rules gave a row is `rule_category_id`, `rule_id` and `rules_checked` on `transactions`, also written only there. The category
  of a row is `coalesce(hand choice, rule_category_id)`: never read `rule_category_id` alone to show or filter. A changed rule changes no existing row; only *Apply
  rules* does, after a preview, in batches, and never a row with a hand choice. A row is looked at by the rules once (`rules_checked`), until a field the rules read changes (clean counterparty, description, IBAN, direction): then `storeOne`,
  `CleaningService.derive()` and `repairTruncated()` set `rules_checked = 0` on a row without a "no category" mark, a hand choice or split included (`TransactionService.RULES_MAY_RESET_WHERE`, #143, #271; only that column is written), and so does `AccountService.update` for the rows of an account whose scope changed (#269, then `CategoryService.categoriseAfterChange()`; the scope is one of the values every write of `rules_checked = 1` is bound to). A new place that deletes a transaction must keep one that has a hand choice, as it keeps one with a note
  (`docs/decisions/88-categories-and-rules.md`). "No category" chosen by hand (#144) is `transaction_no_category`, written only by `CategoryService`; unlike a
  category choice it keeps the rule columns empty, so a new writer of `rule_category_id` must skip a marked row and a new place that deletes a transaction must keep it
  (`docs/decisions/144-no-category-by-hand.md`).
- To do (#725): `/review` is the card (one row at the place `at`, `TransactionService.reviewInboxAt`) or the list; which one is `view=` in the address, then any list parameter (`page`, `offer`, `caught`, `set`, `left`), then the `review-view` cookie. A new redirect of a list post keeps its `page=` so it lands on the list; the card's answers carry `view=one&at=N&done=id`. The tabs are `fragments :: todoTabs` (not `groupTabs`), once in each of `review.html`, `review-one.html`, `review-tab.html` (`NavigationGuardTest`); a test that reads the table asks for `?view=list` (`docs/decisions/725-to-do-page.md`).
- Several rows of one counterparty (#147): the group is the inbox rows with an equal `RuleMatcher.fold` of the shown counterparty on one scope, read in Java in batches (SQL cannot fold), and
  `CategoryService.setHandForCounterparty` writes each row only while `REVIEW_INBOX_WHERE` still holds, so a row the owner dealt with in between is neither changed nor counted
  (`docs/decisions/147-categorise-several.md`). A form that posts the same field twice (`ids`) is tested with a raw body, not the `Map` helper.
- Transfers between own accounts (#96): `is_transfer` and `transfer_with` on `transactions` are derived data written only by `TransferService.recognise()` and the three
  hand actions (`transfer_choice` is the owner's and is never written by a delivery, sync, import or recognition); a new sum of spending or income must add
  `t.is_transfer = 0`, and a new place that shows a category must show a transfer's label instead (`docs/decisions/96-transfers.md`). A pair the owner made by hand
  (#148) is two `transfer_choice` rows of choice `transfer` that point at each other, and `transfer_rejection` is the owner's too: no delivery, sync, import or
  recognition writes either (`docs/decisions/148-hand-pairing-and-proposals.md`). A row of a *recognised* pair can be paired by hand in one step (#227): the pair ends, the old partner is freed and recognised again; a hand pair is
  never taken apart in passing, also when only the partner row carries the choice (`TransferService.pair`, `partnerHasChoice`, `docs/decisions/227-re-pair-in-one-step.md`, `608-transfers-follow-ups.md`); recognition after a commit uses `recogniseAfterChange()`. The "possible transfer" mark of a list row (#228) is
  `TransferService.inProposals(ids)`, which shares `proposable` with `proposals()`: a change to the proposal rule goes there, once (`docs/decisions/228-possible-transfer-mark.md`); a row that names an own account by its counterparty name (#229) is classified in `TransferService.candidate`, also once (`docs/decisions/229-proposals-by-name.md`).
  The list of own IBANs without an account (#149) is `own_iban`, written only by `OwnIbanService`; recognition reads it, an account's IBAN wins over an
  entry, and a row naming an entry is never paired (`docs/decisions/149-own-ibans.md`). The account form (add and edit, not a bank link) refuses an
  IBAN that is an entry (#236, `docs/decisions/236-account-form-and-own-ibans.md`). An entry's name and scope are edited in place (#237, `OwnIbanService.update`); only a changed scope recognises again.
- Review inbox (#92): what is in it is `TransactionService.REVIEW_INBOX_WHERE` only (page, overview count and every write of a remembered rule use it); "left
  uncategorised" is `transaction_review_skip`, written only by `CategoryService` and never a category; a remembered rule's catch writes only rows still in the
  inbox, in short batches, so never widen it to a row with a hand choice. The offer's breadth guard (`RuleOffer`, `CategoryService.checkOffered`) reads generic
  payment words only (`rule-generic-words.txt`), never a company name (`docs/decisions/92-review-inbox.md`).

- Splits (#99): a split (`transaction_split`, `transaction_split_part`) is written only by `CategoryService` and decides the category of its row; the hand
  choice and the rule columns stay underneath it, so removing the split brings them back. The category of a row is no longer `coalesce(hand, rule)` alone: a
  new place that filters, groups or totals by category must go through `TransactionService.where`/`totals` (a split row counts once per part), and a new
  place that deletes a transaction must keep one that has a split. "Needs review" is `transactions.amount_cents <> transaction_split.amount_cents`, worked
  out when read and never stored. Amounts of parts are typed without a sign and parsed by `SplitParts` only (`docs/decisions/99-splits.md`).

- Advances (#156): a part of a split advanced for a person is a row of `split_advance` (written only by `CategoryService`, its own positions), never of
  `transaction_split_part`, so every reader of parts, spending and budgets leaves it out by itself; what came back is `advance_settlement` (only
  `AdvanceService`). A row whose settlements take all of it is neither income nor a refund nor in the review inbox; one that takes only a part (#518) counts for the rest, as it
  would without the link: `TransactionService.PAID_BACK_CENTS` is the one SQL for what was taken, used by `IncomeService.INCOMING_ROWS`/`RECEIVED_CENTS`, the plain-row branch of
  `SpendingService` and `REVIEW_INBOX_WHERE`, so a new sum of income or spending goes through them and adds no rule. The
  open rest is worked out when read (settlements whose incoming row is still booked, not a transfer, still reported). A split with a settled advance is
  locked. The word "payment" cannot be in any Java string literal (`GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope`): the web side says `payback`
  (`docs/decisions/156-advances.md`). A written-off advance (#517) is a row of `advance_writeoff` (only `AdvanceService` writes it): nothing is owed on it and its open rest, worked
  out when read in `SpendingService` (the fourth branch) and in `AdvanceService.load`, counts as spending in a private category in the advance's booking month; linking money to it
  is refused and its split is locked, like a settled one (`docs/decisions/517-write-off-an-advance.md`).
- Changing an account's scope (#531, #503): whether a row is a transfer depends on the scope, so what blocks a change is only known after the recognition of
  transfers has run with the new scope. `CategoryService.scopeChangeBlock` (a rolled-back dry run) and `saveUnlessScopeBlocked` share
  `blockersAfterRecognition`; `outOfScopeChoices` alone skips transfer rows and is not the whole answer. *Clear these choices* removes a split as a whole
  (`docs/decisions/503-scope-change-way-out.md`).
- A part of a split without a category (#258) is a row of `split_no_category_part` (V45, written only by `CategoryService`, its own positions), the same
  pattern as advances, because `transaction_split_part.category_id` is `not null` and every reader joins `category`. A reader that lists or adds the parts
  of a split must be told about it: `SpendingService` has a third `union all` branch with `null as category_id`, and the "No category" filter and its totals
  in `TransactionService` match such a row and add only that part. Every other reader keys off `transaction_split` itself and needed no change
  (`docs/decisions/258-split-no-category-part.md`).

- Transactions CSV (#103): a public interface (`docs/contracts/transactions-csv.md`): columns are only added at the end, never renamed or reordered. It is
  streamed in keyset batches (`TransactionService.exportBatch`) and written only to the response; never to disk, `<data>/tmp/` or the log. A new text column goes
  through `CsvWriter` as text (formula guard); only ids, dates and amounts are numeric (`docs/decisions/103-transactions-csv-export.md`).
  All batches are read inside one transaction (#522, as the zip since #217): `TransactionExport.write` opens it, the zip calls `writeInSnapshot` inside its own.

- Data export zip (#163): a public interface (`docs/contracts/data-export-csv.md`, one `COLUMNS` list per file in `DataExport`, checked against the contract by
  `ExportContractTest`): columns only added at the end, entries never removed. Each entry's `OutputStreamWriter` is flushed, never closed (closing it closes the zip).
  Balances are read in keyset batches (`AccountService.balanceBatch`); a new table is read through its service, not raw SQL in `finances.backup`. Stored columns only,
  no worked-out figure without its age (`docs/decisions/163-data-export-zip.md`). A new file goes at the end of the zip and of `ENTRIES`, with its
  section in the contract; a table without an `id` is ordered by its key (#212). The whole zip is written inside one transaction (#217, WAL: one
  committed state, writers not blocked), so a new file is read inside `DataExport.write` through a service and never through `REQUIRES_NEW` or a second data source.

- Income sources (#118): `income_source`, `income_expected` and `income_choice` are written only by `IncomeService`; what was received is never stored but worked out on read
  from booked incoming rows of private accounts (`t.is_transfer = 0`), and which source and month a row counts for is `IncomeAttribution` only (the owner's choice, then the payer
  by IBAN or name, the amount plays no part, a repeating source's date within `FixedCostService.MATCH_DAYS`). A new sum of income must go through `IncomeService.month`, and a
  new account whose positive rows are not income (#117) must be excluded there (`docs/decisions/118-income-sources.md`).
  The one built-in source "Paid by the business" (#296) is an `income_source` row with `builtin = 'business_paid'` (V30, unique), made only by
  `IncomeService.ensureBusinessPaidSource()` and the migration. What it received is a second, separate query of `IncomeService.month` (`paidByTheBusiness`): the bookkeeping
  rows booked in the month with `is_transfer = 0` and `no_longer_reported_at is null`, amount negated, minus what the owner paid back (an outgoing row of a private account to an own business IBAN, same method). It is never a bank row, so `INCOMING_ROWS`, `countedForASource`,
  `countedAsIncome` and `candidate()` must keep leaving the bookkeeping account out (the expenses stay in spending). `update`, `link` and `pause` refuse it (`BUILT_IN`); only its name can change, through `renameBuiltIn` and `/income/{id}/rename` (#300, as #174 for the private-expenses account), and `remove` is refused
  while expenses are stored (`HAS_EXPENSES`); the owner's last chosen name is kept in `business_paid_name` (V57, written only by `renameBuiltIn`) and a source made again takes it back (#623, `docs/decisions/623-business-paid-name.md`); the view reads `IncomeSource.builtIn()`, never the name. The income page uses `BudgetViews.staleOf`, so the private-expenses
  source's age marks it.
- Pausing an income source (#168): `income_pause` stretches are written only by `IncomeService.pause/resume`; a paused month expects nothing (`SourceMonth.paused`) but a payment from the
  payer still counts for the source, so never decide "expected" from the schedule alone: read `IncomeService.month` (`docs/decisions/168-pause-income-source.md`).
- Budgets (#119): `budget` is written only by `BudgetService` (its SQL is `BudgetRows`; `CategoryService.merge` calls `BudgetRows.merge` inside its own transaction), and
  a row means "from this month on", written for the current month only, so an earlier month never changes. What was spent is never stored but worked out on read by
  `BudgetService.spent` (booked, private, `is_transfer = 0`, `no_longer_reported_at is null`, a split row by its parts); a new sum of spending per category must not use
  `TransactionService.totals` (its outgoing ignores refunds); since #120 a new sum of spending per category goes through `SpendingService` (the one calculation, which also
  applies rule 1 below). Near, over and pace are `BudgetProgress` only, never decided in a view or
  a template. A category with a limit this month cannot be archived and one with any budget row cannot be deleted (`docs/decisions/119-budgets.md`).
- Committed (#194): a fixed cost's `category_id` is written only by the owner's save in `FixedCostService.create/update` (never by matching or a sync); a budget's committed amount is
  `FixedCostService.committed()` (private, categorised, `STILL_TO_COME` this month) and enters `BudgetProgress` as left, near and over but not as pace or percent. A fixed cost whose counterparty IBAN is an own one (`FixedCostService.transferCosts()`, #422) is a transfer: not committed, and not taken out of a budget's forecast spread. A new place that
  deletes or moves a category must handle `fixed_cost.category_id` (merge moves it, delete is refused while it is used). `BudgetService` builds its own `FixedCostService`
  (`docs/decisions/194-fixed-costs-committed.md`).
- Rule 1 (#120, lead): an incoming private transaction counts exactly once. Counted for an income source (`IncomeAttribution`: hand link or payer) it is income and is left out of
  category spending whatever its category or split; otherwise with a split or a category it is a refund that lowers that category and is not income; with neither it is other
  income. `IncomeService.month` and `SpendingService` both follow it (`IncomeService.countedForASource` / `countedAsIncome` use the same `where` and the same `IncomeAttribution`
  call as `month`, never a second rule), so a category used for unlinked income may show negative spending. A bookkeeping row is never income (#170): a positive one is a refund in
  its category or in "no category". The one exception is the built-in source (#296): an expense is also income of "Paid by the business" through its own query in `IncomeService.month` and still counts as
  spending, so each side counts it once and the savings amount does not change; an expense that is a transfer counts as neither. A new sum of income or spending must not add its own rule (`docs/decisions/120-monthly-review.md`).
- Monthly review (#120): `/monthly-review` (`/review` is the review inbox, #92). Averages, differences, biggest changes, the savings rate and "is this month complete" are
  `MonthlyReview` (pure) only; `MonthlyReviewService` gathers the facts, the view only shows them. Every figure must add up from `/transactions` with the same filters
  (`MonthlyReviewServiceTest` checks three months of a fictional year), and a month an account may not fully cover says so instead of showing a confident total.
  The running month is compared up to the same day (`MonthlyReview.comparedThrough`), so its averages differ from those of the same month once it is over; Today, the
  review and `/spending` all read them from `MonthlyReviewService` (`docs/decisions/spending-this-month.md`).
- Which payments are bills is one rule, `finances.sync.Bills` (`docs/decisions/everyday-spending.md`): the forecast and the spending pages both use it. Everyday spending
  plus bills is always all spending; the monthly review, the budgets and `/spending` count both.

- Net worth and the business (`docs/decisions/business-in-net-worth.md`): `NetWorthService.Business` decides what counts. An account line with
  `counted` false is still in `Wealth.lines` (the investment and debt cards use every line), so a new sum of net worth must filter on it. Business
  available stands for the business current **and** savings accounts: never add both.
- Balance history chart (#123): one value per day is `AccountService.dailyHistory`, the carry-forward and the gaps are `finances.money.BalanceSeries` (the
  limit is `FreshnessService.limitDays`, so a gap is where the figure would be stale), the drawing is `finances.web.LineChart` and `fragments :: lineChart`; all
  of it in `long` and never a zero for a missing balance. `thinBankBalances` deletes bank rows only (`as_of_basis is not null`), at the end of `syncAll`.
  Anything that shows amounts on the account page above the list changes the first-occurrence order a test may check (`docs/decisions/123-balance-history-chart.md`).
- Balance rows made by an import (#533, #534, #535, #280): `balance.imported` marks a row a CSV import made; only `AccountService.recordImportedBalances` sets it and only `correctBalance` clears it, and only a marked row may be replaced (by a day that is not at the edge of its file, or any row of a file of values). `balance_import_removal` is written by `removeBalance` (and by `correctBalance` for the old date when the date changes) for a marked row, or an unmarked one on a CSV account without a bank mark (an earlier version's import looks like that), and read by `recordImportedBalances`; nothing else deletes from it. A row that cannot be read leaves out its own day (`ParsedFile.balanceDaysLeftOut`); one whose date cannot be read blocks every day of a bank file. A mapping without an amount and with a balance column is a file of values (`CsvMapping.valuesOnly`), for an investment account only. The data export does not carry these two (`docs/decisions/533-imported-balance-rows.md`, `534-removed-imported-day.md`, `535-balance-days-around-a-refused-row.md`, `280-investment-values-csv.md`).
- The balance of an account is not always the row with the latest date: on a bank account, one typed or imported before the bank last reported waits until the
  bank reaches its day (`AccountService.AHEAD_OF_THE_BANK`). Read it with `list`, `history` (first) or `dailyHistory` (last), never with your own SQL.
- `OwnAddressFilter` answers only on addresses that can be the dashboard's own. A new way to publish the app needs a look at it, and a test that sends a
  `Host` of its own needs a plain socket (`ErrorPagesAndOriginTest.raw`); `docs/decisions/code-review-2026-12-smaller-risks.md`.
- After-tax history chart (#42): one value per local day is `AfterTaxService.days` (latest `as_of` instant of the day, then highest id; never the receipt order),
  the gaps use `AfterTaxService.limitDays()` (the freshness limit in whole days, at least 1) and the drawing is the chart of #123; the page only reads the stored
  history, never the source (`docs/decisions/42-after-tax-history-chart.md`).
- After-tax source change (#45): every `after_tax_value` has a `source_fingerprint` (SHA-256 of scheme, host and path of `AfterTaxClient`'s address; never the port, never shown, exported or logged). Null reads as the current source, a different one is *set apart*; so `AfterTaxStore.current/history/holds/insertValue` always take the fingerprint (null with no address: nothing is set apart) and a new read of the values goes through them, never raw SQL on `after_tax_value`. Only "Remove the old history" (a confirmed POST in Settings) deletes a set-apart value; no fetch, sync, restore or migration does. `claimUnmarked()` runs at start and after a restore or undo (`docs/decisions/45-after-tax-source-change.md`). `after_tax_fetch` has the same column (#625, V59): the fetch list marks a record of another fingerprint as *from the previous source* on read (`AfterTaxFetchRow.earlierSource`, never stored), "same source" stamps the fetch records too, and nothing deletes one (`docs/decisions/625-fetch-list-source.md`).
- Savings goals (#126): `savings_goal` is written only by `SavingsGoalService`; progress, still needed, the monthly amount, "past its date" and "under water" are worked out on read
  by `finances.money.Saving` (months as `Reserving.monthsLeft`), never stored, never in a template, and a goal never feeds a headline number. A share is checked only when it is saved,
  against the newest balance; a later drop flags the goals as under water and never changes a share. A goal without a share holds the whole balance when it is
  the only open one, else it is filled in turn from what the shares leave (`Saving.fill`, `docs/decisions/goals-and-budgets-little-upkeep.md`). A new place that
  shows a goal's progress must show the date of the balance and the `stale` fragment (`docs/decisions/126-savings-goals.md`).

- The local script (#306): `static/app.js` is the only script; a template holds no inline script, no `on…=` attribute and no `javascript:` (`GuardTest.scriptProblems`), and a
  page test checks script with `PageAssertions.ONLY_THE_APP_SCRIPT`, never `doesNotContain("<script")`. The script holds no text a user reads and does no arithmetic: a new use
  has the server write the text (a `data-label` from `messages.properties`) and the script only shows it. Every response carries `script-src 'self'`
  (`ContentSecurityPolicyFilter`), so a new inline script or a script from another host is refused by the browser too (`docs/decisions/306-local-script.md`).

- Notifications (#318): a message leaves only through `finances.outbound.NtfyClient`, built by `NotificationMessages` and sent by `NotificationService.send`, which never throws and logs only the kind and a status or reason code. A new kind of notification adds a value to `NotificationKind`, a builder to `NotificationMessages` and a fixture to `NotificationPrivacyTest` (it fails for a kind without one); its subject is ids and periods only, never a name or an amount. A kind that is not once per event is sent every time; the sent event is stored only after a 2xx, so a failed one is tried again. The classes live in `finances.sync`, not a new package, so they stay under the `risk:high` globs (`docs/decisions/318-notification-channel.md`). Data-problem checks (#319) run in `DataProblemNotifier.check()` after the daily run and after *Sync now* (#413, `SyncNowCheck`: its own thread, one pending check, never in the request, never at start-up), once the two fetches are idle; a failure streak's subject is the start of its first failed attempt, so never use the newest attempt in a subject (`docs/decisions/319-data-problem-notifications.md`). Money warnings (#320) run in `MoneyWarningNotifier.check()` right after it: "over" is `BudgetProgress.over()` and "warns" is `ForecastService.warns`, never worked out again; a figure that stays low is one *episode* (`notification_episodes`, its start is the subject, a hidden figure changes nothing, a failed send keeps it). The free-to-spend threshold is `notification_settings.free_to_spend_below_cents`, the last column of `notification_settings.csv` (`docs/decisions/320-money-warning-notifications.md`). Fixed costs and goals (#321) run in `FixedCostGoalNotifier.check()` after it, and also after *Sync now* (#460, the same `SyncNowCheck` thread, after the data-problem check, each in its own try): a price change and a missing charge are the `FixedCostService.flags()` as they are and their subjects hold ids and a transaction or month (no stored state), a goal under water is `SavingsGoalStanding.underWater()` and one episode per goal (`notification_goal_episodes`; a goal with no balance, paused, without a share or on an archived account changes nothing, a reached or removed goal loses its episode) (`docs/decisions/321-fixed-cost-goal-notifications.md`).
- Messages about spending (`docs/decisions/spending-messages.md`): the rules are `finances.money.SpendingSignals` and *Today* shows what they say, so never work "well above usual" out again. A shop's name goes in a message only when none of its payments has a bank account number (`SpendingService.Payment.toAccount`): otherwise it can be a person. The weekly one (`WeeklySpendingNotifier`) runs on `WeeklyDigestScheduler`'s thread, at the same day and time as the to-do digest.

- Business fixed costs (#175): the tool's list (`business_fixed_cost`) is shown only and replaced as a whole by every valid answer; it is never read by a headline, a forecast
  or `FixedCostService`, and the owner's `fixed_cost` table is never touched by it. A new sum that reads it must say why it does not count the same cost twice (the after-tax
  amount already counts them). `Freshness.Limits` has eight components now; the older constructors keep the defaults of the later ones (`docs/decisions/175-business-fixed-costs.md`).

- Page shell (#317): `fragments :: nav` is a `<header>` (skip link first, then the one `<nav>`) and the footer sits after `</main>`; `AccessibilityGuardTest` checks labels and the shell, `DemoDataTest` the rendered landmarks, one `h1` and heading order. A new control needs a label, a new chart a caption or `role="img"`, and a link or summary on its own line 44 px (`docs/decisions/317-accessibility-pass.md`).

## The target machine

- Low memory, possibly shared with other services: the heap cap is real. Stream large result sets.
- arm64: a dependency with native code (sqlite-jdbc) must ship an aarch64 Linux binary.

## Tests and CI

- Thymeleaf's `~{fragments :: nav}` also selects every other `<nav>` element in that file, not only the
  one with `th:fragment="nav"`: never put another `<nav>` in `fragments.html`. Methods read by a template on a package-private record must be `public`.
- The same holds for a page's `~{::title}`: it selects every `<title>` in the template, an SVG's tooltip `<title>` too, and evaluates it in the head's scope. A page whose SVG has a `<title>` (the review bars, #445) passes `~{::head/title}`.
- A savings goal's standing and a reservation's build-up are worked out on read from their latest anchor, never stored: a past month shows a goal as it stands now (#286), and what a reservation built up in a past month only when no edit has moved the anchor since (`Reserving.buildIn`, #243); otherwise the page says *not known* and shows no figure.

- On a CI failure, read the check-run annotations:
  `gh api repos/{owner}/{repo}/check-runs/<job id>/annotations`.
- A page test that inserts its own rows right after its context is ready races any thread started on `ApplicationReadyEvent` for
  SQLite's one writer (`SQLITE_BUSY` in the test's setup, #378). The start-up catch-up thread (`StartUpCatchUp`) is off in every test
  context (`src/test/resources/config/application.properties`); a new start-up thread that writes needs the same switch, never a longer
  busy timeout.
- A test that depends on today's date breaks on the first of the month: build the data relative to
  now, not a fixed date.
- A test that checks the log (hard rule 11) captures with `finances.LogCapture` (#324): the code's own log, which is the
  opening thread's lines plus every `finances.*` logger, never a `ListAppender` on the root logger. The test JVM also runs
  threads left over from earlier classes (cached Spring contexts, fake servers, fetch threads) that log at DEBUG at the same
  time. `LogCaptureTest` refuses a test that uses the root logger.
  Library lines (outside `finances.*`) are kept only at INFO and above: at DEBUG they carry random hashes and temp-folder
  digits that a short forbidden token such as `987` matches by chance (#449, `docs/decisions/449-log-capture-library-debug.md`).
  A page test that makes requests opens `LogCapture.open(context)` (#326): it also keeps library lines at INFO and above from the request threads of that
  context's own Tomcat (the pool's thread-name prefix, so another cached context's threads never match), and expects a line from them, for example
  Spring's WARN for `GET /accounts/abc` (`docs/decisions/326-log-capture-request-threads.md`).

## Pull requests and labels

- A PR that conflicts with `main` gets no `CI` and no *Claude review*, not even when it is marked
  ready: GitHub starts no `pull_request` workflow for it. Check `mergeable` before marking ready.
  After the rebase the push starts `CI` but not the review (it starts only on opened, ready and
  labelled): add `re-check` (remove it first if it is there) once the PR merges cleanly.
- The labeler runs as `pull_request_target`, which uses `main`'s `labeler.yml`: a PR that adds a
  risky path labels only the PRs after it is merged, not itself.
- The review in CI decides what is risky from the PR's changed paths and the base branch's
  `labeler.yml` (`.github/scripts/risky-files.sh`), not from the `risk:*` label, which the labeler
  may not have set yet when the review starts. The same list goes to the `risk-checker`, and the
  post step refuses a review of risky files without a `risk-checker:` line.

- A refusal of a form names its field (#651): add the message-key start to the form's list in `FieldErrors`, give the input `th:attr` for `aria-invalid` and `aria-describedby` and a `fieldError('<id>')` after it, and pass `errorField` from the controller (`refused(..., form)`). On a page with several forms that each keep their own refusal (the account page) use `errorOf`/`fieldErrorOf` with a field attribute per form, and unique ids. Java strings must not contain "payment" (`GuardTest`), so the debt terms inputs are `termsMonthly` and `monthly`.

- A `@SpringBootTest` class deletes its temporary data folder only after its context is closed (#735): `TemporaryDataFolder.create`, `@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)` above `@SpringBootTest`, `@DirtiesContext`, and a `private static final Path DATA`; never `Files.walk(DATA)` in an `@AfterAll`, which runs while SQLite still creates and removes `-wal` and `-shm` (`docs/decisions/735-close-context-before-cleanup.md`). The `finances/web` classes still do the old way (#782). A thread of a service that only gets `shutdownNow()` in its `@PreDestroy` still holds a SQLite connection after the context is closed (#796): every `@PreDestroy` that owns a thread goes through `ExecutorStop` (it waits, at most 10 s), `ExecutorStopTest` checks every class that makes an executor, and `TemporaryDataFolder.delete` refuses a folder with `finances.db-wal` or `-shm` left (`docs/decisions/796-wait-for-app-threads-on-close.md`).

## Git and GitHub from a Claude cloud session

- GraphQL is blocked: `gh pr create`, `gh pr edit`, `gh pr ready`, `gh issue view` fail. Use REST:
  - read an issue: `gh api repos/{owner}/{repo}/issues/N`
  - open a draft PR: `gh api repos/{owner}/{repo}/pulls -f title=… -f head=… -f base=main -F body=@file -F draft=true`
  - labels: `gh api repos/{owner}/{repo}/issues/N/labels -f 'labels[]=release:patch'`
    (remove: `gh api -X DELETE repos/{owner}/{repo}/issues/N/labels/<name>`)
  - ready for review: `gh api -X POST repos/{owner}/{repo}/pulls/N/ccr/ready_for_review`
- The local `origin/main` can be stale in a fresh session: `git fetch origin main` before you branch from it (a reset to the stale ref
  silently drops files).
- Shallow clone: `git fetch origin main` before pushing, else the push re-sends everything (HTTP 413).
  Rebasing a PR branch: read its old tip with `git ls-remote` and push with
  `--force-with-lease=<branch>:<old sha>`.
- Never `pkill -f` with a pattern contained in the command itself: kill by PID.

- An answer to the AI assistant (`finances.assistant`) leaves the machine: every one goes through `Answer.masked`, and a new tool needs a line in
  `assistant/tools.json` and one in `AssistantTools.run`. `GuardTest` refuses a string with *payment* in main code, so its fields say *transaction*.
- Shown dates (#736): only `DateText` formats a date or a time for a page (`DesignGuardTest` refuses `DateTimeFormatter.ofPattern(` and `ISO_LOCAL_DATE` in `finances.web` elsewhere); `DemoDataTest.noPageOfTheDemoShowsADateInTheIsoForm` fails on any `yyyy-mm-dd` in a page's text. A view field that is also a form value, a link or a `datetime` stays ISO and the page reads a `...Text` accessor (`FixedCostViews.Row.expectedText()`); never parse a shown text back (`docs/decisions/736-dates-everywhere.md`).

## Build environment

- The Maven wrapper downloads Maven with `wget`/`curl`; in a cloud session wget needs
  `ca_certificate=/root/.ccr/ca-bundle.crt` in `~/.wgetrc` (see `/root/.ccr/README.md`).
- A cloud image may have only JDK 21: `apt-get install openjdk-25-jdk-headless` and set `JAVA_HOME`.
- A `notice warning` draws its own sign in CSS (#851): never put a `\u26A0` in the message of one (`DesignGuardTest`). The "?" summary keeps its full 44 px box: no negative block margin on `details.help > summary`.
