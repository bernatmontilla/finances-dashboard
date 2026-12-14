# 729: Wealth pages, the figure first

First slice of #729 (the Wealth group: Net worth, Savings goals, Runway). The two reviews are #765.

## What changed

- `/wealth`: the net worth with its age, then the chart, then the cards (kinds, scopes, investments, debts,
  savings goals, runway, accounts). The runway line is a card of the grid instead of sitting between the figure and the chart.
  The page's own text is one *Details* at the end of `main`; one short sentence under the figure says what net worth is.
- `/runway`, `/goals`: no `?` page help; the page's own text is one *Details* at the end.
- A card's `?` help became one shown sentence, or went into that card's own *Details* (the debts note, the
  investments measuring note, the goals note, the runway history method).
- Chart names: `fragments :: namedLineChart(chart, nameKey)` puts the card heading on the `figure` as `aria-label`.
  `lineChart(chart)` is a wrapper that passes no name, so the account page, the build-up pages and the forecast are unchanged.
  `AccessibilityGuardTest.everyLineChartOutsideTheListedPagesHasAName` keeps the list of pages that call it from growing.
- *Under water* is said once: `goalRow(row, markUnderWater)` leaves the row mark out where the account's own notice stands above the rows
  (`goalBlock`, the wealth card, the monthly review). The notice has the warning sign. The edit page of a goal keeps the row mark.
  A goal past its date keeps its mark on every page: it is a different cause for each goal.
- `/wealth` goals card: name, how far it has come (or paused, or met) and the past-date mark. Share, date, monthly amount and
  still-needed are on `/goals` only.

## Assertions that changed (hard rule 3)

- `WealthPagesTest.theKeyFigureAndTheChartComeFirstAndTheRestIsInCards`: no `page-help` any more; the intro is a *Details* at the end.
- `WealthPagesTest.underWaterAndPastDateGoalsCarryTheirMarks`: *Under water* once, as the notice with its sign, no row mark.
- `WealthPagesTest.twoGoalsWithSharesOnOneAccountAreBothListedWithTheirOwnProgress`: the short card no longer shows the percent,
  the monthly amount or "No target date".
- `WealthPagesTest` (nine tests): a card's text is cut at its own `</section>` (`cardFrom`) instead of at the next card, because the cards changed order.
- `RunwayPagesTest.theWealthPageShowsTheSameLineBetweenNetWorthAndHistory` and `...AndMarksItStale`: the runway card is after the chart.
- `RunwayPagesTest.withoutAPrivateSavingsAccountThePageSaysWhyAndTheOverviewHasNoLine` is unchanged: `runway.none` keeps its words.
- `GoalsPagesTest.theUnderWaterMarkAndThePastDateMarkHaveTheirOwnClasses`: the notice, not the row mark, on `/goals`; the mark on the edit page.

## Counting sentences

`DemoDataTest.theWealthPagesOpenOnTheirFigureNameTheirChartsAndKeepEachCardToTwoSentences` counts the full stops of the paragraphs of each
card outside a *Details* and a *figure* on the `full` demo. A `notice` (the under-water warning, one per account) is not counted.

## Not changed

No figure, no URL, no calculation. `monthly-review.html` changed only in the `goalRow` call.
