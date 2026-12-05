# 383: the forecast says what a budget leaves after its fixed costs

Part of the M7 bundle #551. #208 already takes a fixed cost of a budget's category out of that budget's spread; this makes it visible.

- **Where**: a folded section *Budgets and their fixed costs* under the periods, one line per budget and month in which a counted fixed
  cost of its category falls: "Sport, 2027-04: €50.00 for everyday spending after €50.00 of fixed costs". A weekly period holds only a
  part of a month, so the figure is per month, not per period line. No line for a budget with no charge in the month.
- **Figures**: `ForecastService.budgetEvents` returns them as `ForecastService.BudgetTake` while it works out the spread, from the same
  numbers (`left` is exactly what is spread; `fixedCosts` is the same `chargesOf` sum), so the page and the balance cannot disagree. When
  the charges are larger than the limit, `left` is €0.00 and the sum of charges is shown as it is. A transfer to an own account takes
  nothing out (#422) and so is not in the sum.
- **Age**: nothing new is read; the page's age line covers it.
