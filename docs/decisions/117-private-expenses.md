# 117: Private expenses from the bookkeeping tool

Built from issue #117 on top of `docs/contracts/private-expenses-source.md` (version 1, followed exactly and not changed),
`18-after-tax-source.md` (the transport, the thread, the freshness rule), `8-transactions-store.md` (identity and the owner's data) and
`99-splits.md` (the split that no longer adds up). Release level: minor.

## Where things are

- `db/migration/V19__BookkeepingSource.java` (Java) widens the `source` CHECK of `account` and `transactions`; `V20__private_expenses.sql`
  adds `private_expenses_fetch`, `private_expenses_state` and a unique index that allows one `bookkeeping` account.
- `finances.accounts`: `Source.BOOKKEEPING`; `AccountService` (`bookkeepingAccount()`, `ensureBookkeepingAccount()`, `everyAccount()`, the
  refusals, `list` leaves the account out); `TransactionService.deliverFromBookkeeping` with `Removal` and `BookkeepingDeliveryReport`;
  `TransferService`, `FixedCostService`, `FixedCostProposalService`, `ReservationService` leave the account out or refuse it.
- `finances.outbound`: `PrivateExpensesClient`, `PrivateExpensesToken`, `PrivateExpensesException`.
- `finances.sync`: `PrivateExpensesMapping` (pure, streaming), `PrivateExpensesService`, `PrivateExpensesStore`, `PrivateExpensesReason`,
  `PrivateExpense`, `PrivateExpensesFetchRow`; `SyncScheduler` and `FreshnessService` use the service.
- `finances.money`: `Freshness.Limits` has a seventh component `privateExpensesHours` (default 48, `finances.freshness.private-expenses-hours`);
  the five- and six-argument constructors stay.
- `finances.web`: `PrivateExpensesViews`, the section in `settings.html`, `POST /settings/private-expenses/{test,full,confirm}`, the age line
  of `transactions.html`, the read-only account page, `BankController` (*Sync now*).

## Decisions

- **Widening the CHECK without copying a row.** `V19` follows SQLite's documented procedure for such a change (ALTER TABLE, "other schema
  changes"): inside Flyway's transaction it reads `schema_version`, turns `writable_schema` on, replaces the exact text of the two
  constraints in `sqlite_schema` (`account` and `transactions` only), refuses to go on unless exactly two tables changed and both now hold
  the new text, raises `schema_version` by one, turns `writable_schema` off and requires `integrity_check` to say `ok`. A failure rolls
  the whole migration back. Rebuilding the two tables would copy every row across more than ten referencing tables under enforced foreign
  keys. `BookkeepingSourceMigrationTest` runs it on a V18 database with data in the tables that refer to the two (row counts and the
  transactions are identical, `foreign_key_check` is clean, `bookkeeping` is accepted and `other` still refused). It is a Java migration
  because SQL cannot read the schema version and write it back plus one. `BackupService.newestKnownMigration` reads `*.sql` only, so `V20`
  stays an SQL migration (V19 is older), and a V18 backup restores through the same Flyway run (`BackupServiceTest`).
- **Why the one account is outside `AccountService.list`.** Everything that assumes a balance, a bank link or a CSV mapping reads that list
  (headlines, overview, accounts page, freshness, fixed costs, bank attach). The account holds no balance, so leaving it out of the one list
  puts it outside all of them. A page that names or filters transactions uses `everyAccount()`, which adds it. The account is created with the
  first valid applied answer (inside its transaction), is scope private and kind current, never archived and never edited: archiving would make
  `store()` refuse every later fetch, and a changed scope would turn the expenses into business spending.
- **Sign.** The stored amount is `Math.negateExact(amount_cents)`: spending is negative, a refund positive. A refund is never income:
  `TransactionService.totals` adds a bookkeeping row's amount, whatever its sign, to *outgoing* (it lowers spending) and leaves it out of
  *incoming*. This is one condition in the query (`a.source = 'bookkeeping'`); the contract requires it and the spec's "not counted as incoming
  income" tests it.
- **Removed is `no_longer_reported_at`.** It already means "the source no longer reports this row", and `store()` clears it when a row comes
  back, which is the contract's "restored". Bank rows carry it only while pending, so adding `t.no_longer_reported_at is null` to the booked
  totals, `bookedSpending` and the review inbox changes nothing for them. Nothing is deleted: the owner's note, category and split stay in their
  own tables. Only rows dated on or after the asked `from` can be marked, and only when they are not in the answer.
- **The guard** counts inside the same transaction, before anything is written: `would_remove` is the counted (not removed) rows of the
  window that are not in the answer. More than 20, or any and all of them, and nothing is written, not even `transactions_delivered_at`; the
  fetch is recorded `guarded` with the number and its `from`. *Confirm* fetches again with that `from` and applies the removals
  (`Removal.CONFIRMED`); it does not store the held-back answer (a second copy of the data, and the tool's list is authoritative anyway).
- **An answer older than the newest applied one** writes no row and is recorded `ok` with `older_note`. The newest applied `as_of` is its own
  row (`private_expenses_state`), because the fetch records are pruned to 100.
- **Freshness** is `Freshness.afterTax` with `limits.privateExpenses()`: one rule for a source with its own `as_of` (exactly 48 h is fresh, an
  `as_of` up to 5 minutes ahead counts as age 0, a failed or held-back newest fetch is `SOURCE_FAILED` with its code). A source that has stored
  nothing yet shows nothing stale: there is no figure. A bookkeeping account's standing is the source's.
- **Windows.** The first fetch (no answer applied yet) and *Fetch everything* ask from 1 January of last year (the contract's own example); the
  daily run and *Sync now* ask from today minus 90 days in the clock's zone. A failed first fetch is still a first fetch.
- **Parsing** is a token stream with one small tree per expense (`readTree` of the current object), never the whole body as a tree. The answer
  as a whole is judged before its expenses (version, `as_of`, currency, echoed `from`, then the list), so the reason does not depend on field
  order. A refusal is a code plus the name of one contract field from a fixed list (stored in `reason_field`, never a text of the answer):
  `private_expenses_fetch` has that column besides the ones the spec lists. `FAIL_ON_TRAILING_TOKENS` is off on the mapper because Jackson 3
  checks it after every `readTree(parser)`; the end of the answer is checked by hand. A duplicate key anywhere (also inside an expense) is
  `not_json`, as for the after-tax source.
- **Transport.** `PrivateExpensesClient` is a copy of the after-tax client with `?from=` and an 8 MiB body, not a shared class: the two
  exchanges have the same limits today, and a change to one must not reach the other. The whole exchange has 10 seconds, a redirect counts as
  a status other than 200 and the token never leaves for another host.
- **Threading.** One daemon thread and one flag, as for the after-tax fetch: never under the bank sync's lock. *Test*, *Fetch everything* and
  *Confirm* wait for the fetch (bounded by the cap) and redirect with `ok`, `failed` or `busy`; no GET calls the source.
- **Logging.** One INFO line per fetch with the trigger and the outcome code. No URL, token, id, counterparty, description or amount, and no
  exception object, in any log or message; `PrivateExpensesViews` is under the same `GuardTest` rule as the other source views.
- **`category_hint`** is only in the raw text of the row (the expense object as compact JSON). No rule condition reads it (left out, below), so
  it sets no category. A rule on the counterparty categorises a new expense as for any transaction (`CategoryService.categoriseNew()` runs after
  the transaction, in its own try).
- **Reservations and fixed costs.** A reservation cannot be closed against a private expense and a private expense is no fixed-cost charge,
  match or proposal: the money did not leave a private balance, and those features are about private balances.
- **The CSV export** lists the expenses with scope `private` through the account's scope; its contract is unchanged, so a removed expense is
  exported like a counted one (a `removed` column is a follow-up).

## What stays as it was

The two source contracts, the transactions CSV format, migrations V1 to V18, the backup format (a V18 backup restores and ends at version 20),
the release asset names, the health endpoint, the configuration property names and the layout of the data folder. New: the property
`finances.outbound.private-expenses.url`, `finances.freshness.private-expenses-hours` and the file `secrets/private-expenses-token`.

## Left out

A rule condition on `category_hint`; a `removed` column in the CSV export; closing a reservation against a private expense; renaming the
bookkeeping account; business costs from the bookkeeping tool; `src/*/java/db/**` in the `risk:high` globs (the Java migration matches none).
