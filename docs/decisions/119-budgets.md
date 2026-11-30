# 119: monthly budgets per private category

## What was decided

- **Storage.** One table, `budget(category_id, from_month, limit_cents, currency, set_at)` with the primary key (category, month) (V22, only
  creates the table). A row means "from this month on, the limit is X"; a null limit means the budget was removed from that month on. The limit
  of month M is the row with the greatest `from_month` not after M (`BudgetHistory.limitIn`, pure). Setting, changing and removing always write
  the row of the current month (`BudgetService`, the month is today in the application's zone), so doing it twice in a month overwrites that
  row and an earlier month never changes. A limit for a future month cannot be set: the page shows nothing for a month that has not begun.
  What was **spent** is never stored: it is worked out when read, so a sync, an import, a restore and a migration have nothing to write and
  nothing to lose (hard rule 10). The backup is the whole database file, so its format does not change; an older backup migrates to V22
  with an empty `budget` table (`BackupServiceTest`, `MigrationV22Test`).
- **Only `BudgetService` writes the table**, through `BudgetRows` (all the SQL on it). The one other caller is `CategoryService.merge`, which
  has to rewrite the rows inside its own transaction (a separate call could leave a half-merged state) and so uses `BudgetRows.merge`. This
  keeps the public constructor of `CategoryService` as it was (five test classes build it by hand).
- **Setting is guarded inside the statement.** `BudgetRows.putIfActive` writes a limit only `where exists` an active category of the private scope or
  both, and `BudgetService.set` refuses with `ARCHIVED` when it wrote nothing, so a limit cannot slip in behind a concurrent archive (as the archive's
  own guard stops the other order). Merge rewrites only the months whose limit changed, so an unchanged row keeps its `set_at`.
- **Which categories.** Active, and of the private scope or both scopes. A business-only category and an archived one are refused, each with its
  own reason; so are a limit of zero, a negative one, one above 1,000,000,000.00 (so no product of cents can overflow a `long`) and a non-euro
  amount (`BudgetException.Reason`). The web form takes a typed amount, so only the service can see a currency other than euro.
- **What counts as spent** (one grouped query in `BudgetService.spent`, every value bound, not `TransactionService.totals`: its `outgoing` ignores
  refunds): booked rows of accounts of scope private, archived accounts and the `bookkeeping` account included, `is_transfer = 0`,
  `no_longer_reported_at is null`, booked within the month. A split row counts each part in its own category with the part's signed amount; any
  other row in `coalesce(hand choice, rule category)`; a row with no category in none. Spent is minus the sum of the signed amounts, so a refund
  (an incoming row, also a private-expense refund stored positive, #117) lowers it, and it may end below zero and is shown as it is.
- **Progress** (`BudgetProgress`, pure, `long` cents, `Math.*Exact`): left = limit - spent (may be negative); over = spent > limit; near = not
  over and `spent * 100 >= limit * nearPercent`; on track (current month only) = `spent * daysInMonth <= limit * dayOfMonth`, so equality is on
  track and nothing is rounded; the percentage is for display only (rounded down, 0 when spent is not above 0). A past month has no pace.
- **`finances.budgets.near-percent`** is a whole number from 1 to 100, default 80, read as a `@Value` in `BudgetService`; another value fails the
  start-up with a message naming the property (`StartupFailureTest`), like the freshness limits. README has its row.
- **Overview.** A notice in the block style of the fixed-cost and review lines lists each budget of this month that is near or over (name,
  "spent of limit", the word "over the limit" when it is) and links to `/budgets`, with the age line of the page. It is absent with no budgets and
  with none near or over.
- **Merge.** At every month in the union of both categories' `from_month`s the target's limit becomes the sum of the two limits that applied then
  (a missing or removed limit counts as nothing; nothing plus nothing stays a removal), then the merged category's rows are deleted
  (`BudgetHistory.combine`, `BudgetRows.merge`, in the merge's transaction). Past months stay readable: combined spending against the combined
  limit. A merged category without a row changes nothing.
- **Archive and delete.** Archiving is refused (`BUDGET_CURRENT`) while a non-null limit applies this month; the guard is also in the `update`
  statement, as the delete's is, so a limit set in between still stops it. The owner removes the budget first; the category's past months stay on
  the page, marked archived. A category with any budget row, a removal included, cannot be deleted (`BUDGET_HISTORY`, also inside the guarded
  `delete ... not exists`; the foreign key is the last line). The categories page hides *Delete* for such a category (`CategoryViews`); the merge
  page says how many budget rows move.
- **Age (hard rule 9).** The page and the overview notice show the age of what spending is read from, in the shape of the income page
  (`FixedCostBasis`, `IncomeViews.basis`, a `budgetBasis` fragment with its own wording): the oldest delivery of the private accounts in use and
  of the `bookkeeping` account when it exists, and the stale mark of the first stale one. The bookkeeping account's standing is the source's own
  (`FreshnessService.standing`), which `FixedCostViews.staleOfAll` leaves out, so `BudgetViews.staleOf` adds it.
- **Months.** `/budgets?month=YYYY-MM` works like `/income`: an unreadable month shows its error and no table (status 400), a month after the
  current one shows a line saying it has not begun and no form and no link to the next month.
- **Nothing is logged but counts**, and a refusal names its reason only (hard rule 11); a test reads the log.

## Differences from the spec, and what was assumed

- **Archived private accounts are not in the age line.** The spec lists the private accounts in use plus the bookkeeping account. An archived
  account's rows still count for the months they are in (a test says so), but it takes nothing new, so its age would only repeat "old". If the
  owner wants it in, it is the same one-line change `IncomeService.basis` has (add the accounts of the rows shown).
- **Removing writes a null row even when nothing existed before.** Set and remove in the same month leaves one row with a null limit, which
  also keeps the category from being deleted ("any budget row"). That is literally the spec; a cleanup that deleted such a row would be a
  separate decision.
- **Pace is also shown for a budget that is already over**, so the page says both "over the limit" and that spending runs ahead of the month.
- **Two new `CategoryException` reasons** (`BUDGET_CURRENT`, `BUDGET_HISTORY`) carry the archive and delete refusals, so the categories pages
  show them with the controllers they already have; `BudgetException` is for the budgets page.
- **The demo** (`DemoData`) gets one grocery payment dated today, so this month always has spending in Groceries and its budget can be made
  to stand at about 90 percent whatever the day of the month is; its limit is worked out from what was spent.

## Known follow-ups from the UI check (not fixed here)

The wording of the stale basis line in the demo, the spacing of the overview notice, and the widths of the budget forms at wider screens. The
state of a budget is a word (near, over) with a class (`budget-state near|over`, colours from the `--owed` and `--danger` tokens, which both have
a dark-mode value); the month links are 2.75rem tap targets (`.month-nav a`, which the income page shares).

## Left out (own issues: #194 to #199)

Fixed costs shown as committed in a budget's "left" (needs an optional category on a fixed cost), a notification when a budget is passed (M6),
business budgets, carrying over what is left, pending transactions counted as spent, and a limit for a future month.
