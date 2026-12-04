# 388: Overdue and due-later fixed costs in the budget row

The budget row (#194) counts every private fixed cost of the category that is still to come this month as committed, an overdue one
included. The row now also says how much of that amount is overdue and how much is due later: *"€25.00 of it is overdue, €10.00 is due later this month."*

- The split is `BudgetService.BudgetRow.overdueCommittedCents()` and `dueLaterCommittedCents()`, summed from `FixedCostMonth.overdue()`
  (the one rule of #21/#63: still to come with a charge date before today). The two add up to `committedCents()`; a view never adds amounts.
- **No number changes.** The total committed, `left`, near, over and the bar are untouched (`BudgetProgress` is not changed), and the
  existing line *"€X committed to fixed costs …"* stays as it was. The extra line appears only when something is overdue, so a budget
  without overdue fixed costs looks as before. The folded list already marks each overdue one.
- A day-of-month dependence stays out of the tests: the unit test builds the months by hand; the page test only needs a charge date
  today (never overdue) and, skipped on the first of a month, one on the first.
