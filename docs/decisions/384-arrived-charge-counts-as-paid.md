# 384: A booked charge that was never matched counts the month as paid

Follow-up of #208 (a fixed cost counted twice in a budget and in the forecast) and of #63/#22 (matching and flags).

## Problem

A fixed cost's charge that was booked but never linked (matching links only an amount within a tenth, #63) kept the month "still to
come" and, once the date passed, overdue. The balance had already paid it, yet the budget counted it in *spent* and in *committed*, and the
forecast counted a late fixed-cost event.

## Decision

`FixedCostService.standing`, the one status every page reads, has a new step after *link*: the **arrived charge**. The order is now
tick, skip, untick, link, arrived charge, otherwise still to come. The fixed-costs page, the overview, budgets and the forecast follow
without code of their own.

- The arrived charge is the newest (`isLater`) of `windowCharges(cost, expected)`: booked spending of the counterparty, on an account of the
  scope (the fixed cost's own account when it has one), not on the bookkeeping account, linked to no fixed cost. There is no second
  definition of "the counterparty's transaction".
- Only for a fixed cost that `canBeMatched` and for an occurrence not ticked, skipped, unticked or linked, whose window has begun
  (`expected - MATCH_DAYS <= today`). Any amount counts; one within a tenth is unlinked only until `matchPayments` runs.
- The month then shows as paid by that transaction (`payment`, `isPaidByMatch`), with its booking date and paid amount.
- Nothing is stored and a GET writes nothing. A link is still written only by `matchPayments` (gotchas #63).
- The price-change flag is unchanged and still asks. *Keep* clears the flag and the month stays paid by that charge; *take over* goes
  through `update` and links it, so the month is paid by a match with the same transaction.
- The owner's untick wins over an arrived charge as over a link: `untick` writes `fixed_cost_unpaid` when a link **or an arrived
  charge** is there, so `matchPayments` leaves the month alone afterwards.
- `skip` refuses a month that is paid, now also one paid by an arrived charge (it asked the stored tick and link rows before; it now
  asks the status).
- A fixed cost without a counterparty stays by hand (choosing the transaction by hand is #68). A charge outside the 7-day window keeps the
  missing flag and *Mark paid*. `MATCH_DAYS` stays 7.

## Cost

One `windowCharges` read per running fixed cost with a counterparty that is still to come and whose window has begun, per read; the flags
already do the same on every page read.

## Assertions that changed (hard rule 3; this issue changes that behaviour)

- `FixedCostServiceTest.theAmountMustBeWithinATenthOfTheFixedCostInCents`: the -89.99 and -110.01 cases are now `PAID` by an arrived
  charge; the test asserts no link plus the new status.
- Two more tests asserted the same old behaviour and changed the same way: `aChargeBeyondATenthIsNotMatchedAndFlagsAPriceChange` (the
  month is `PAID` by the arrived charge, still not linked, flag still raised) and
  `changingTheAmountMatchesAgainButTheOwnersUntickSurvivesTheUpdate` (after the amount goes to 200.00 the link drops, and the unlinked 100.00
  charge still marks the month paid instead of "still to come").

## Notes

- `untick` deletes the tick first and then looks for an arrived charge, so unticking a hand-ticked month that has an unlinked charge in
  its window writes `fixed_cost_unpaid`: otherwise the untick would flip straight back to paid. For a skipped month with an arrived
  charge it also writes the row; harmless, the skip wins in `standing`.
- Two fixed costs with one counterparty and different amounts stay the known limit of #71 (left out in the spec): while one's charge is
  unlinked, the other can show paid by it too. (Solved since: `code-review-2026-12-bugs.md`, point 6.)
- An untick made because of an arrived charge covers the whole month (`fixed_cost_unpaid`): a real charge that arrives later does not link
  and does not flag, and the month stays "still to come" until it is ticked by hand. That overstates what is still to pay, the safe
  direction.
- After #313's restyle (the table of #435) the test `aChargeAtAnotherPriceThatWasNeverMatchedShowsTheMonthPaidWhileThePriceFlagStillAsks`
  asserts on the row: the paid line in `col-date`, the flag word in `col-state`, and no "still to come" or overdue word. Same behaviour,
  new markup.
