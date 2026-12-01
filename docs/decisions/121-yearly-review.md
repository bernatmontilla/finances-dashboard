# 121: the yearly review

The yearly review (`/yearly-review`) of the private scope is the monthly review (#120, `120-monthly-review.md`) summed over a calendar
year. It adds no rule of its own to summing: a month on this page is that month's monthly review to the cent
(`YearlyReviewServiceTest` checks every counted month and every category against `MonthlyReviewService`).

## One way to sum

- Spending: one `SpendingService.spending(January of the year before, last counted month)` call. A month's spending is the sum of every
  category and "no category", which is `MonthlyReview.Result.totalSpentCents`.
- Income: `IncomeService.month(M)` for each counted month (`allIncome`, each source's `received` and `expected`, `otherTotal`). Rule 1 of
  decision 120 applies unchanged, and a payment counts for the month it was meant for.
- History start and the accounts' facts come from `MonthlyReviewService` (its `historyStart()` and `accountFacts()` became package-visible,
  not copied). The completeness check is `MonthlyReview.gaps(from, to, ...)`, the range form of what the monthly review does for one month:
  stale and "delivered before the end" are checked against the end of `to`, "starts late" against the first day of `from`. The monthly
  review calls it with `from == to`; its behaviour and assertions did not change.
- The pure rules (`finances.money.YearlyReview`) decide totals, furthest months, the comparison and the gaps; `YearlyReviewViews` formats and
  picks keys and links, and only works out bar widths.

## Months counted

A month counts when it is over (not the current month or later, like the monthly review) and not before the month the history starts in.
Months before the history are shown as "no data", never as 0 in a total or an average. The current year counts January (or the history
start) to the last full month and says so ("the year is not over"). A year after the current one, or the current year in January, has no
month over: one line and a link to the latest reviewable year, status 200, no figures. An unreadable year is 400 (four digits, 0002 to 9998).

## Furthest above and below

Spending only: the average is the year's spending over the counted months (`MonthlyReview.average`, so rounded as in the monthly review);
the furthest-above month is the counted month with the largest positive difference, the furthest-below the most negative one. A tie goes to
the earlier month. Fewer than two counted months, or equal months, show neither.

## Against the year before

Each category's figure over the counted months is compared with the same calendar months of the year before (January to the last counted
month of the year, for a year so far): a partial year is never compared with a full one. The comparison is shown only when the history starts
on or before January of the year before; otherwise one line says that there is no full year before, or that the year before has data from
a month on only. A category spent only in the year before is still listed. "No category" is last and never a "change".

## Links and bars

Each month links to its monthly review; each category's figures link to `/transactions` with `scope=private`, the first day of the first
counted month to the last day of the last counted month (the year before: the same months), and `category=<id>`/`none`. An income source's
year figure is not a link: the transactions page cannot filter by source (left out, issue #248).
Bars are inline SVG drawn by the template: widths are whole numbers from 0 to 100 (`cents * 100 / max`, in `long`, at least 1 for a
non-zero amount, none for zero or below); no `style` attribute, no script, nothing from another host; the figures stay as text.

## Not done

Net worth over the year (M5), tax figures, exporting the review; a demo data set of a year and a half for `scripts/dev/demo.sh` (#249);
a filter by income source on the transactions page (#248).
