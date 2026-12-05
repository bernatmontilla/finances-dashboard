# 242: fixed costs in the monthly review

- The section reads `FixedCostService.reviewOf(scope, month)`, which reads `history(scope)` for the one month. The
  fixed costs page and the review therefore use the same rules and cannot disagree. Nothing is stored; a read
  writes nothing.
- The issue named `FixedCostService.flags`. Those flags answer for *today* (the previous and this month) and
  would be wrong for any other reviewed month, so the review uses the month's own history instead. *Missing* is
  the history's `MISSING`; *changed price* is a charge paid by a booked transaction at an amount outside the
  one tolerance of the matching (a tenth, `ReservationService.amountClose`) from the amount the fixed cost has
  **now**. A fixed cost whose owner has taken the new price over is not marked, because then the price matches.
- Private scope only, like the rest of the page. The history reaches twelve full months back; an older month
  says so in one line instead of an empty section.
- *Still to do* gets one line when a fixed cost with a counterparty has no payment found (missing, or still inside
  its window). A fixed cost without a counterparty cannot be matched, so it is listed as *Not marked* with a note
  and does not count as to do. A skipped month is listed and does not count either.
- The number first: the section opens with the counts, the lists sit behind the shared *Details* fold. Fixed
  costs are shown only and change no figure of the page. The page's own age line (the delivery of the private
  accounts) is what these matches rest on, as the section says.
