# 504: the forecast does not average a fixed-cost payment that was never matched

Part of bundle #634 (M8). Left out of #207.

## Problem

A payment of a fixed cost that is booked but not linked to it (the amount is more than a tenth off, so `matchPayments` leaves it alone)
was counted twice: as everyday spending in the average of its category (#207), spread over every later month, and, in a later month, as the
fixed cost's own event. Since #384 the status of the charge already treats such a payment as paid (no late event for that month); only
the average still read it as ordinary spending.

## Decision

- `FixedCostService.arrivedPayments(from, to)`: for the occurrences of those months (and the month on each side, since a payment is booked up to a week from its date), the newest booked charge of the counterparty in the
  window that `standing` counts as the payment (the same rule, any amount), for a fixed cost that is not paused and can be matched,
  whose occurrence has no link, was not unticked or skipped, and whose window has begun. Read only, nothing stored.
- `ForecastService.averageEvents` leaves out `matchedTransactions()` plus `arrivedPayments(...)` over the months the average reads
  (the n months before this one, and this month, which is spread as "what is left").
- An unticked month keeps counting as ordinary spending, as for a match (#207): the owner said it was not paid.

## Left out

A payment booked more than seven days from its expected date, or one with another counterparty name or IBAN than the fixed cost's, is
not recognised as the fixed cost's: the owner ticks the month or fixes the fixed cost. No new matching rule was added.

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.

## Differences from the status of a charge (on purpose)

A month the owner ticked still counts (the fixed cost already left once), an ended fixed cost counts for the months before its end date, and
a paused one or one without a counterparty counts for nothing (as in `standing` and `matchPayments`).
