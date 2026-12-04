# 375: clean up old fixed-cost links after a change of rhythm or first charge

## Decision
`FixedCostService.update` now also checks the links of earlier months when the rhythm or the `first_due` changed. A link whose month
has no charge under the saved schedule (`schedule().chargeIn(month)` is empty: a month off the new rhythm, or before the month of the
new first charge) is dropped. `matchPayments()` then frees and re-links under the new schedule, as for #184.

## Why these choices
- The window is not checked again. A link in a month that still has a charge stays, even when its payment is now more than
  `MATCH_DAYS` from the new expected date: the fixed cost keeps no history of its schedule, so checking again would wipe the past
  whenever the debit day moved. Same reasoning as the amount in #69 and #184.
- The month test is `ChargeSchedule.chargeIn`, the one place that says which months have a charge. It runs in the same single read and
  single delete as #184; the scope, account and counterparty tests still run only when those terms changed.
- A month the owner unticked keeps its link (#22); ticks, unticks, skips and kept prices are never touched. Only `update` cleans.
- Moving `first_due` earlier and changing only the amount still leave every earlier link.
- The assertion of `changingOnlyTheAmountOrTheRhythmLeavesEveryEarlierLinkAlone` is changed because the spec changes the behaviour: it
  is split into an amount-only test (unchanged assertion) and rhythm tests (a change to quarterly now drops the off-quarter months).

## Left out
A history of a fixed cost's schedule: #483. Cleaning up after end, pause and resume: #484.
