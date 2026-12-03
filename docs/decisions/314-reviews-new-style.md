# 314: monthly and yearly review in the new style, with category charts

The Monthly review and the Yearly review follow *Look and use*: number first, details on tap, colour never alone, one colour per category
everywhere. No figure changes, no route, form field, stored row, migration, dependency or script file. It covers #245 (bars per category).

- **No calculation moves.** Totals, averages, biggest changes, incomplete gaps and the savings percent stay in `MonthlyReview` and `YearlyReview`.
  The views only work out bar sizes, in whole numbers from 0 to 100, with the existing `YearlyReviewViews.bar(cents, max)` (decision 121: zero or
  below draws nothing, anything above zero draws at least 1). The only domain change: `YearlyReview.Line` also carries `monthsCents`, one
  `OptionalLong` per listed month (empty for a month not counted, otherwise the category's spending, 0 when none); the counted entries add up to
  `spentCents`.
- **Monthly page order**: heading, `?` help, month navigation, age line, `#incomplete` (never folded, above the figures), `#summary` (income, spending
  and savings rate, large; `#savings` is the rate figure and keeps the saved amount and the share or the no-income sentence under it; each figure
  has the *incomplete* mark when the month is), `#spending` with the bars, the `.cards` grid with `#changes` and `#todo`, then `#income` and
  `#budgets`. The intros of the page, income, spending and budgets are behind a `?` (`help` fragment) with their text unchanged. A negative
  saved amount keeps its minus sign and also the `--over` colour (`.review-figure.negative`).
- **Spending bars**: one `aria-hidden` inline `<svg class="review-bar">` per line (track and fill, as the budget bar of decision 312). The row carries
  the category's `cat-N` class (`CategoryColour.cssClass`, decision 302) and the fill is `var(--cat)`. *No category* has no `cat-N`; its row is
  `.no-category`, which sets `--cat` and the fill to `--muted` (grey; `--planned` slate means *reserved*, so it cannot also mean *not categorised*).
  The average is a thin `line.average-mark` (with a halo, like the month mark of decision 312), drawn only when there is an average above zero.
  One scale per page: the largest of every spent and average amount, *No category* included, so bars compare between categories. The words
  (*Spent X*, *average of N months Y*, above or below, archived, the left-out `<details>`) stay beside every bar.
- **Yearly page order**: heading, help, navigation, age line, the notices, `#incomplete`, `#summary` (the year's three figures from the same
  `SavingsView`), `#months`, `#categories`, `#furthest`, `#income`.
- **Months as columns**: `ol.month-chart`, one item per listed month: an `svg.bars` with two columns (`rect.bar-income` left, `rect.bar-spent` right,
  both against the year's largest amount) and under it the month as a link to its monthly review (the short name `yearlyReview.month.short.N` is
  what is seen; the `YYYY-MM` text is for screen readers). A month before the history has no columns and no link. The figures per month and the
  total (`#months-total`) are in a folded table (`fold`), so they are text too. The `data-label` pattern and the hidden `.chart-readout` are
  unchanged; `app.js` `bars()` only sets the readout's text now (it no longer moves it into the item, a column is too narrow) and listens on
  `ol.month-chart`. Without the script the folded table has the same values.
- **Categories as a table** (the #308 pattern: a grid per row below 64rem, a real table from it, explicit roles): category (colour dot, name),
  spent in the year, months, year before. *Months* is one `aria-hidden` svg with twelve slots, so every row lines up (January first), one small
  column per counted month above zero, in the row's colour (grey for *No category*). Each row has its own scale: the tallest month of the row is
  100 high, and the year figure beside it gives the size (one scale for the table would leave small categories without a shape).
  `YearlyReviewViews.monthBars` does the arithmetic.
- **Kept**: every route, query parameter, link target and element id of the two pages (`incomplete`, `income`, `spending`, `spending-no-category`,
  `spending-total`, `budgets`, `savings`, `changes`, `todo`, `months`, `months-total`, `furthest`, `categories`, `categories-no-category`,
  `categories-total`), and every existing message key and text, except these two texts, which no assertion checks and which would otherwise be wrong:
  `yearlyReview.legend.income` / `.spent` (*Upper bar* / *Lower bar* became *Left column* / *Right column*) and `yearlyReview.months.intro` (*bars*
  became *columns*).
- **Assertions changed (hard rule 3)**: none. Existing assertions on the two pages pass unchanged; new ones cover the order, the bar sizes, the
  colour class, the grey *No category*, the average mark and its edges, the month columns and the category table.
- **Left out** (filed as unlabelled issues): folding the income lists (#443), renaming *No category* (#444), values on hover for the small bars
  (#445), a stacked category chart per month (#446).
- **Build note**: the cloud session had only JDK 21 (the project needs 25), so the tests were run locally with `-Djava.version=21`; CI is the
  build on 25.
