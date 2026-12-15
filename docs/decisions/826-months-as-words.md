# 826: months read as words (December 2026), not 2026-12

Issue #826 (left out of #736). Part of M11. Only what a page shows changes: no figure, route, form field, stored value, export or
CSV changes. URLs, query and form values, hidden fields and stored values keep `yyyy-MM`.

## What

- `DateText.monthAndYear` (`December 2026`) is the form for a month heading, a link of the month switch and a month in a sentence.
  `DateText.shortMonthAndYear` (`Dec 2026`) is new and is used only in the Month column of the yearly review table, the one table
  of twelve month rows. `DateText` is still pure and has no clock.
- Where a view record is both shown and read back (`BudgetViews.MonthView`, `IncomeViews.MonthView`, `MonthlyReviewViews.Nav`,
  `BudgetViews.PlannedView`) the record keeps its ISO field and gets an accessor for the page (`monthText()`, `previousText()`,
  `nextText()`, `lastText()`, `fromText()`). Nothing parses a shown text back. A list of months in a `<select>`
  (`fromChoices()`, `ReceivedRow.linkChoices()`) is a list of `MonthChoice(value, text)`: the option posts `yyyy-MM` and shows words.
- Every other view record is shown only, so its field holds the shown text: `YearlyReviewViews.MonthView.month` (and the new
  `shortMonth`), `FurthestView.month`, the months of `ReviewView` (`startsIn`, `beforeFrom`, …), `ForecastViews.TakeView.month`,
  `WealthViews` (debt-free month, payoff month, `countedFrom`, assumed months), `DebtViews` (`debt.payoff`, assumed months),
  `TransactionViews.Link.month`.
- The income source form says `Expected in December 2026` (`expectedMonthText`); the hidden `expectedMonth` keeps `yyyy-MM`.
- No message text changed: the keys keep their placeholders, only the argument is in words now.

## Guards

- `DesignGuardTest.dateFormatsOutsideDateText` also refuses `ISO_DATE` and `getDisplayName(` (a month or day name made by hand)
  in `finances/web` outside `DateText`; its seeded test has one example of each and one that is fine.
- `DesignGuardTest.noTemplateFormatsADateOrAMonthItself`: no template contains `#temporals` or `#dates.format` (none did; a seeded
  example proves the guard fails).
- `DemoDataTest.noPageOfTheDemoShowsADateInTheIsoForm`: the pattern is now `yyyy-mm` with an optional `-dd`, over the pages it
  already walked plus last month's Budgets, Income and Monthly review, the yearly review of that year and a transaction a fixed
  cost is matched to. The guard cannot tell `YearMonth.toString()` as data from shown text; this page-text check is the backstop.

## Tests that changed on purpose (hard rule 3)

Only expected shown text; none was loosened. See the PR description for the list.

## Left out

Filed as #834 (yearly review captions through `DateText`), #835 (non-breaking space inside a date or month) and #836 (months in
exports stay `yyyy-MM`, to write down).
