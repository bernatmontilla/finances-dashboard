# 631: Yours in total

The owner (2026-12-05): *Business available* "is also my money and should be counted". Planning round 6 keeps the two headline numbers and
adds their sum as one folded line below them (`plan-round-6.md`).

## Changes decision 19

Decision 19 said "no page shows their sum". That now holds for every page **except** the overview, where *Yours in total* is the sum of
*Private free to spend* and *Business available*, folded. Two existing assertions changed with it (hard rule 3, the spec changes the
behaviour): `HeadlinePagesTest` (the fresh overview no longer says the sum is absent; the "no page shows it" test now covers every page but
the overview) and `OverviewPagesTest` (the sum is on the overview only inside the fold, not among the two numbers or in any other card).

## What it is

- `BuildUp.yoursInTotal(privateResult, businessResult)` is the only place the sum is made, in `finances.money`, from the two finished
  results: no new calculation of either part. `Math.addExact`; an overflow, or a sum `Money` cannot show, is `tooLarge`, never wrapped.
  Negative stays negative (the page says *Below zero*).
- Shown only when both parts are. Otherwise there is no figure, no partial sum and no list of the part that is shown; the fold says why with
  each hidden part's own reason and link (the same texts as the headline: no source, no value yet, no balance yet, too large).
- Age: the older of the two parts' ages (the parts' own `oldest` line), shown as the age badge in the fold and, short, on its line. Stale when
  either part is; the fold names the stale part and its stale lines with the reasons the headline gives. Rule 9 holds: the amount is never
  shown without its age and stale word.
- The line is a closed `<details>`: *Yours in total*, the sum, the short age and the word *Stale* on the summary; inside, the explanation,
  the age badge, the stale parts, and both parts as lines with their age and a link to their build-up.
- Not used anywhere else: not in the forecast, runway, budgets, notifications, the digest or the export.

## Left out

Nothing.
