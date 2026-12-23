# This month's spending on Today, down to the payments

The owner's first question is where the money goes, to adjust habits while the month is still running. Until now the only answer was the
review of the last full month. There is no issue for this work; the owner approved it in the project chat after the review of December 2026.

- **Today opens with what was spent this month**: the total against the usual, the five largest categories (a single sixth is named, more
  are one line) and *Not categorised*. *Free to spend* stays directly below, in the key number size. The card is left out as long as there
  is no booked row at all.
- **The usual** is the average of the months before, twelve at most, the same months the monthly review always used. For the running month
  each of those months counts up to **the same day of the month** (`MonthlyReview.comparedThrough`): a month of 23 days against whole months
  would say "less than usual" until the last day. On the last day, and for a finished month, whole months are compared. The day is said in
  the text ("Usual by 23 December"). A bill that moves by a few days shows as a difference for those days; that is true at that moment, and
  the page behind it names it.
- **A category leads to `/spending?month=…&category=…`**, not to the transactions list: the counterparties, largest first, each a fold with
  its payments (`<details>`, so it works without the script), then a link to the transactions list with the same filters. Counterparties are
  grouped by the folded name the rules use (`RuleMatcher.fold`); a split counts per part. `MonthlyReviewServiceTest` checks that the
  counterparties of every category add up to its line in the review.
- **What made a change** (`MonthlyReview.behind`): the counterparties that moved the same way as the category, each by at least a tenth of
  the change, three at most. One that was not paid this month explains a fall. Nothing is said when many small ones did it together.
- **The monthly review opens on the running month**, "so far". What can only be told when a month is over (the savings rate, fixed costs,
  reservations) is left out until then. A delivery before the end of a month that has not ended is no reason to call it incomplete, but one
  of more than two days ago is (`MonthlyReview.DELIVERY_DAYS`): the month is compared up to today, so the days after that delivery are
  missing from it, and that is too early for the stale mark of a CSV account (14 days). Today and the category page say it too.
  The private-expenses source never starts late in the running month: it always delivers from the first of January of last year on.
  It leads with the total, the categories and what changed most with the counterparties behind it; the rest is one fold. *Part of this month
  may be missing* is said once, under the total, with the accounts in its fold; the mark beside each figure is gone. Every figure is still
  above or in the same block as that box and the age line (hard rule 9).
- **The filters of the transactions list stay folded when one is in use.** Each filter in use is a small label above the rows that takes
  itself off (`TransactionViews.applied`); a whole month is one label. The fold opens by itself only for a field that cannot be read.

**Not chosen.** A forecast of the month's end ("on course for …"): it would guess at bills the fixed costs already know. A comparison with
last month alone: one odd month would set the norm. Categories as links to the transactions list only: it shows rows, not shops.

**Left out.** *Not categorised* is not listed under *What changed most*, as before: it is a gap in the filing, not a habit.
