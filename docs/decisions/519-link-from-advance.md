# 519: link a repayment starting from an advance

Part of the M8 bundle #641. #156 linked a repayment from the incoming transaction's page; this adds the other way round.

## What was decided

- **Each open advance on Plan → Advances has a link** (*Link money that came back*) to `GET /advances/{id}/payback`. That page lists the incoming rows that
  could have paid it back, newest first (at most 100), and each is a link to the existing form `GET /transactions/{id}/payback?advance={id}`. There is no
  second form and no second save: the rules, the exact-sum check and the refusals stay in `AdvanceService.link`, so the two ways cannot disagree.
- **Who is a candidate**: booked on or after the day the advance was paid, and able to be a repayment by the rules of `link` (booked, incoming, not a
  transfer, still reported, a private account that is not the bookkeeping one, not from an own IBAN, no split, no income link), and **not linked to any
  advance yet**. A row that already pays something back is edited on its own page, where its amounts are filled in. `AdvanceService.candidatesFor`
  is the one place that decides it; the page adds nothing.
- **The form starts filled in**: opened with `?advance=N` for an advance that is open and offered, and only while the row pays back nothing yet, the
  advance's amount starts as the smaller of what is open of it and the row's amount. What was typed or already linked always wins. An unknown or closed
  advance in the query fills in nothing; a value that is not a number is a 400.
- A closed (fully repaid, or not counting any more) or unknown advance has no page: 404.

## Left out

Nothing. Reading the incoming row's own data (name, IBAN) to guess the person is not done: the owner picks.
