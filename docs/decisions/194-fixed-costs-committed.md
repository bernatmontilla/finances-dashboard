# 194: a category on a fixed cost, and fixed costs still to come as committed in a budget

## What was decided

- **Storage.** `fixed_cost.category_id` (V32, only adds a nullable column and a partial index). Every existing fixed cost keeps none; a backup from
  before restores and migrates to V32 with every `category_id` null (`MigrationV32Test`). The data export `fixed_costs.csv` ends with `category_id`
  and `category` (appended columns only, `docs/contracts/data-export-csv.md`).
- **By hand only (hard rule 10).** Nothing but the owner's save writes the category: no sync, import, matching or rule. The form offers the category of
  the newest matched transaction (`FixedCostService.offeredCategory`; for a proposal, its newest charge) by pre-selecting it with a hint, and stores
  nothing until the owner saves. Nothing is offered for a split transaction, one without a category, an archived category or one of the other scope.
- **Which category.** Optional. A new or changed choice must exist, be active and be of the fixed cost's scope or of both
  (`CATEGORY_NOT_FOUND`, `CATEGORY_ARCHIVED`, `CATEGORY_OUT_OF_SCOPE`). Keeping the stored one passes even when it was archived since, so an archived
  category does not block editing the fixed cost; a change of scope checks it again. The old `create` and `update` signatures stay: `create` stores no
  category, `update` keeps the stored one.
- **Committed.** Current month only. A fixed cost counts when it is private, has a category and is still to come this month (`FixedCostService.months`
  decides the status; an overdue one counts). Paid, skipped, paused, ended and not-this-month ones commit nothing: a paid one is already in *spent*
  through its categorised transaction, so counting it would double it. A match the owner unticked is still to come and counts again.
- **Progress.** `BudgetProgress.of(spent, committed, ...)`: left = limit - spent - committed; over and near use spent + committed. Pace and percent stay
  on spent, because they measure how fast money goes and committed money has not gone yet. The five-argument `of` is the one with nothing committed.
  Consequence: the overview notice can list a budget that is near or over because of what is committed (the M6 "budget passed" notification should
  follow the same figure).
- **Arrived but not ticked.** A charge that arrived but is not matched or ticked (for example a fixed cost without a counterparty) counts as spent and as
  committed until the owner ticks it; the folded list shows it with the "date passed, not marked as paid" flag.
- **Page.** A budget with something committed shows "X committed ..." and, folded in a native `<details>`, the fixed costs with amount and expected
  date. A budget with nothing committed looks as before. A past month shows no committed line.
- **Age (hard rule 9).** Committed rests on the same private accounts' deliveries as "still to come". `BudgetService.basis()` also includes the account a
  committed fixed cost leaves from, even when it was archived since, so the stale mark covers it. No second age line.
- **Category lifecycle.** Merge moves the fixed costs to the target in the merge's transaction. Delete is refused while a fixed cost uses the category
  (`IN_USE`, `Usage.fixedCosts`, the guard is inside the statement). Archive is not blocked by a fixed cost (a budget already blocks it, #119).
- **Differences from the spec.** `BudgetService` builds its own `FixedCostService` (it needs only the JdbcClient, clock, accounts and transactions it
  already has) instead of getting one injected, so the public constructors, which about ten test classes call, stay as they are.

## Left out (filed as issues)

Committed amounts on the monthly review and the forecast, bulk category proposals, splitting overdue from due-later in the budget row, and
categorising matched transactions from the fixed cost's category.
