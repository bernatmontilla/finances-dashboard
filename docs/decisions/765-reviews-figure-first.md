# 765: Monthly and Yearly review, the figure first

Second slice of #729 (the Wealth pages are `729-wealth-figure-first.md`).

## What changed

- Both reviews open on the month or year switch, then three key-figure cards (*Income*, *Spending*, *Saved*), then the age line (`budgetBasis`), then the
  notices, then one grid of section cards. No `page-help` and no `?` remain; the page's own text is one *Details* at the end of `main`
  (`details review-intro`), also on the `notOver` branch.
- The third figure leads with *Saved €X* (what is left); the savings rate, or *Savings rate* as a label with the no-income sentence, is under it.
  `#savings` keeps its id and the `negative` class.
- `#incomplete` (the causes) stands after the figures and is the only place the gaps are named; each figure, section total and yearly category keeps its short
  `incomplete` mark (hard rule 9). On the yearly page `noData` stays where the figures would be; `notComplete` and `startsIn` come after the figures.
- Sections are `section.card` inside one `div.cards.review-cards`, ids and order as before. `#spending`, `#months` and `#categories` take the whole row.
- A card's intro is one shown sentence (budgets) or sits in its own *Details*: spending (intro and bars), reservations, goals, yearly categories and yearly
  income (with the payments note); the income, fixed-cost and month-figure folds that already existed took their intro as first paragraph.
  The fixed-cost fold is now always there, so the intro shows also when no cost had a charge.
- The yearly category table is the `.table` part (`table year-categories`, `col-amount`), blocks below 700 px; links, `#categories-no-category`,
  `#categories-total` and the `cat-N` classes are unchanged. The `.review-table` CSS is gone.
- Chart names: `ol.month-chart` is in a `figure.month-figure` named by the `#months` heading; each category's hidden month list is in a
  `role="group"` named `Spending per month: <category>` (`yearlyReview.bars.name`), `Not categorised` for the grey row. `.chart-readout` is still a direct
  child of `#months`, so `app.js` is untouched.
- Plain words: `monthlyReview.fixed.summary` is one sentence; the two incomplete intros, `monthlyReview.intro` and `yearlyReview.furthest.none` were
  shortened without removing what they say. Nothing a figure depends on was deleted.
- Key figure size: `--key-size` from 64 rem, `--title` below it (three columns from 40 rem would break a number such as 1,234.56 at 40 px). The amount of a
  figure may wrap at its space (`white-space: normal`) so a long figure never scrolls the page.

## Assertions that changed (hard rule 3)

- `MonthlyReviewPagesTest.theThreeFiguresComeFirstThenTheBarsThenTheCardsThenTheDetails`: the intros are in `details review-intro`, no `<details class="help">`.
- `MonthlyReviewPagesTest.aMonthWithMoreSpendingThanIncomeShowsTheNegativeSavingsWithItsSign`: `card review-figure negative`; the label `Savings rate` is a `span`.
- `MonthlyReviewPagesTest.anIncompleteMonthShowsItsNoticeBeforeTheFiguresAndMarksEachOfThem`: the notice is after the figures (and before the first card), by the spec.
  The three marks are counted in the `#summary` section only.
- `MonthlyReviewPagesTest` fixed costs: the summary reads `1 paid, 1 missing or not matched yet, 1 paid at another price.`
- `YearlyReviewPagesTest`: no `<details class="help">`, the page text in `review-intro`; the table class is `table year-categories`.

New: `DemoDataTest.theReviewPagesOpenOnTheirThreeFiguresNameTheirChartsAndKeepEachCardToTwoSentences` (no paragraph or sentence before the figures, three figures,
at most two sentences per card outside a *Details*, chart names).

## Not changed

No figure, URL, query parameter, link target or calculation; no `fragments.html`, no `app.js`, no Java under `src/main`.
