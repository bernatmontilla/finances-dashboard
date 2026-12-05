# 244: link categorised incoming money to an income source

Part of the M7 bundle #551. Under rule 1 (#120) an incoming private row with a category or a split that no source claims is a refund of that
category, so it left the income page and nothing offered to link it.

- **Choice**: a list on the income page, not an action on the transaction page. The link action and its rules already exist
  (`IncomeService.link`, `POST /income/transactions/{id}/link`) and work for a categorised row; what was missing was a place that shows such a row.
  The list reuses the form of *other income* (source, month), so the transaction page stays as it is.
- **What it lists**: `IncomeMonth.categorised()`: the rows `IncomeService.month` used to skip silently (booked, private, not a transfer, not an
  advance repayment, no source claims them, with a category or a split), of that month. It is filled by the same loop and the same
  `where`, so it cannot disagree with the figures; it is in no total and adds no account to the basis.
- **Effect of linking**: the row is attributed to the source, so rule 1 counts it as income and `SpendingService` leaves it out of its category
  (the shared `countedForASource`); *Not linked any more* (`decide`) on the source row brings it back to the list. Nothing is stored beyond the
  existing `income_choice` row.
- **Text**: the folded list says what a refund is and what linking changes, in `income.categorised.intro`.
