# 385: ages on the overview's budgets and still-to-come cards

Follow-up of #307. Hard rule 9: a figure from a source is shown with its age.

- **Budgets card.** `OverviewController` now works out `budgetBasis` whenever the month has a budget (`budgetMonth.rows()` not empty),
  not only when something is near or over. The basis is a sibling after `#budget-attention`, so it shows once in both states and never
  behind *Details*. "All budgets are on track." shows only when a budget exists and none needs attention. With no budget the card is
  the link only. This changes one assertion of `OverviewPagesTest` (the empty installation no longer says "on track"): the spec asks for it.
- **Still to come.** The `fixedBasis` fragment moved out of the per-scope `<details>`, right after it. The note and the link stay inside.
- **Wealth card.** `WealthViews.Glance` carries the names of the accounts without a balance, shown after the hidden text as on the wealth page.
- **Test.** `OverviewPagesTest` now has a fake after-tax source. Private 1,234.56, business current 150.00 and after-tax 100.00: 1,334.56 is
  on no part of the page, and net worth (1,384.56) is its own figure.
- A `th:replace` on an element runs before its `th:if`: a fragment that takes a possibly null argument goes in a `th:block th:if`.
