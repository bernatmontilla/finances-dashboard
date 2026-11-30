# 69: Fixed costs matched against past months (back-fill)

Follow-up of `63-fixed-costs-matched.md` and `22-fixed-cost-flags.md`. `matchPayments()` linked a payment only for the previous, this and
the next month's occurrence, so a transaction booked earlier (imported CSV history, a fixed cost entered with an old first charge date)
never showed its fixed cost. M4's review and budgets need that link history.

## What changed

- The occurrences matched are every month from `YearMonth.from(first_due)` up to the next month where `ChargeSchedule.chargeIn` has a
  charge, once the window has begun (`expected - 7 <= today`). Nothing before `first_due` is matched.
- What matches is unchanged: the same counterparty rule, tolerance (a tenth, `ReservationService.amountClose`) and 7-day window; the same
  global sort (amount gap, date gap, transaction id, fixed cost id) and greedy assignment. Linked, unticked and skipped occurrences are
  left alone; a link is never moved; only `fixed_cost_match` is written.
- One read per fixed cost, not per month (`matchPayments` runs after every sync on a small machine): `chargesBetween(cost, from, to)` reads
  the counterparty's booked, unlinked spending over the open occurrences' range; each charge is then paired in memory with the
  occurrences whose window holds it. `windowCharges(cost, expected)` is `chargesBetween` over one window, so the flags (`priceChange`,
  `missing`) behave exactly as before. It is still the one place that says which transactions are the counterparty's.
- `update` is unchanged: it drops the links of this month and later and calls `matchPayments()`. Moving `first_due` earlier therefore
  back-fills the new months; a changed amount keeps the links of earlier months (old payments at the old price).
- No migration, no new text, no template change, no headline number or flag change. A past charge beyond the tolerance is not linked and
  raises no flag (flags look at the previous month only).

## Load

The read of one fixed cost spans its open occurrences. Occurrences outside the span of the stored booked spending (oldest to newest
booking date) are not read, so an old first charge date does not widen the read beyond the data. A gap in the middle of a long history
still keeps the range wide: the counterparty test runs in Java, so one run reads the scope's booked spending once per such fixed cost.
Accepted for now; pushing the IBAN test into SQL is the next step if a sync gets slow on the reference machine.

A month the owner ticked by hand can still get a link (as in #63, a tick still wins); it now reaches all of history.

## Behaviour change

Existing tests asserted nothing about a month older than the previous one staying unlinked, so none was changed or loosened.

## Left out (filed as issues)

Proposals start at the newest charge; no payment history on the fixed costs page; old links are not cleaned after the counterparty,
account or scope changes; paused and ended fixed costs are not back-filled.
