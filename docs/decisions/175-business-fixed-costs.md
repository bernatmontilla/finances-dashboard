# 175: Business fixed costs from the bookkeeping tool

Built from issue #175 on top of the owner's decision of planning round 5 (`plan-round-5.md`): a third source contract,
`docs/contracts/business-fixed-costs-source.md` (version 1, written here), built against a fake server the way private expenses was
(`117-private-expenses.md`). The costs are **shown only**: never subtracted from *Business available*, because the after-tax amount from the
same tool already counts them. Release level: minor.

## Where things are

- `db/migration/V38__business_fixed_costs.sql` (SQL, so `BackupService.newestKnownMigration` sees it): `business_fixed_costs_fetch`,
  `business_fixed_costs_state` (one row, `applied_as_of`) and `business_fixed_cost` (the stored list, the tool's `id` is the key).
- `finances.outbound`: `BusinessFixedCostsClient`, `BusinessFixedCostsToken`, `BusinessFixedCostsException`; `package-info` names the third host.
- `finances.sync`: `BusinessFixedCostsMapping` (pure), `BusinessFixedCostsReason`, `BusinessFixedCost`, `BusinessFixedCostsFetchRow`,
  `BusinessFixedCostsStore`, `BusinessFixedCostsService`; `SyncScheduler` starts the fetch and waits for it with the other two.
- `finances.money`: `BusinessFixedCostsSummary` (per month, per year, still to come, overdue; pure); `Freshness.Limits` has an eighth component
  `businessFixedCostsHours` (default 48, `finances.freshness.business-fixed-costs-hours`); the five-, six- and seven-argument constructors stay.
- `finances.web`: `BusinessFixedCostsViews`; the sub-section in `fixed-costs.html`, the line in `overview.html`, the section in `settings.html`
  with `POST /settings/business-fixed-costs/test`; `BankController` (*Sync now*).
- Demo (`src/test/java/finances/dev`): a fake source with fictional costs.

## Decisions

- **Transport** is a copy of the after-tax client (no query, 10 s for the whole exchange, no redirect), with a body of 256 KiB instead of 64 KiB: a
  list of fixed costs is small, has no history window and holds well over a thousand entries in 256 KiB. Not a shared class, as in 117: a change to
  one exchange must not reach another.
- **`next_due`, not first-due plus rhythm.** Only the tool knows whether a charge was paid; the dashboard reads no business transactions, so
  `ChargeSchedule` could not tell a paid charge from an unpaid one. The tool says which charge is next.
- **The whole list is replaced.** Nothing on these rows is entered by the owner (hard rule 10), so a replacement loses nothing, and the costs are shown
  only, so a wrong empty list changes no figure. That is why there is no removal guard as for private expenses. A valid empty list therefore empties
  the stored list, and the fetch is `ok`.
- **An older answer writes nothing** and is recorded `ok` with a note, as in 117; the newest applied `as_of` is its own row, because the fetch records
  are pruned to 100.
- **Freshness** is `Freshness.afterTax` with `limits.businessFixedCosts()`: one rule for a source with its own `as_of` (exactly 48 h is fresh, an
  `as_of` up to 5 minutes ahead is age 0, a failed newest fetch is `SOURCE_FAILED` with its code). Nothing stored means nothing is stale. The stale
  reason of this source is its own message key (`businessfixedcosts.reason.<code>`), chosen in `BusinessFixedCostsViews`, not in `AccountViews`.
- **Parsing** reads the answer as one small tree (at most 256 KiB), not a token stream: the whole answer is judged in the order of the contract's table
  and then the costs, one by one, in list order. A refusal is a code plus the name of one contract field from a fixed list (`reason_field`). A negative
  amount has its own code (`negative_amount`) and so has an unknown rhythm (`rhythm`).
- **Totals** are `amount_cents × rhythm.perYear()` per year and a twelfth of that rounded up with `Math.ceilDiv` per month (the rule of
  `FixedCostService.summary`), in `Money`, never `double`. The tool's costs are **not** added to the owner's own business totals: different ages.
  The example in the issue's *Done when* 5 says that 100.00 monthly plus 1,234.56 yearly come to 1,434.56 a month; they come to 2,434.56 a year and so
  202.88 a month (a twelfth). The unit test uses the twelfth, which is what the rule says.
- **Still to come** is every cost whose `next_due` is on or before the last day of the current month in the clock's zone; one before today is also
  *overdue* (the existing words). A later one is listed on the fixed costs page only.
- **Display.** The business group of the fixed costs page is shown also when the owner has no business fixed cost of their own, and then does not say
  that none is running. The overview's *No fixed costs or reservations are open* is shown only when the tool has nothing to come either.
- **Threading and logging** are as in 117 and 18: one daemon thread and one flag, never under the bank sync's lock; *Test* waits (bounded) and
  redirects with `ok`, `failed` or `busy`; no GET calls the source; one INFO line per fetch with the trigger and the outcome code, and no URL, token,
  id, name, counterparty or amount; `BusinessFixedCostsViews` is under the `GuardTest` rule of the other source views.
- **`SyncScheduler`** keeps its older constructors (they pass no business source, as the tests that use them expect); the autowired one has it.
  The wait for the fetches before the daily checks includes this fetch, and its cap is the slowest of the three timeouts plus a minute.

## What stays as it was

The two older source contracts, the transactions CSV format, the data export CSV zip, migrations V1 to V37, the backup format (a V37 backup restores
and ends at version 38), the release asset names, the health endpoint, the configuration property names and the layout of the data folder. New: the
property `finances.outbound.business-fixed-costs.url`, `finances.freshness.business-fixed-costs-hours` and the file
`secrets/business-fixed-costs-token`. `AGENTS.md` rules 4 and 7 and `docs/product/PRODUCT.md` already name the third source (planning round 5).

## Left out

A notification when the source fails two days in a row; a file for these costs in the data export CSV zip; matching the tool's costs against the owner's
own and flags for them; these costs in the forecast, budgets or runway; notes and categories on them. They are filed as their own issues.
