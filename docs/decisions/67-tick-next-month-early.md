# 67: Tick next month's fixed cost occurrence early by hand

Left out of #63. An owner who pays a fixed cost ahead (a yearly insurance in the month before, rent on the 28th for the 1st) could only
tick it once the month began.

## What changed

- A running fixed cost that has a charge **next month** gets, in its menu, *Mark next month as paid*; once ticked it says *next month marked as
  paid already* in its row and the menu offers *Next month not paid after all*. `POST /fixed-costs/{id}/tick-next` and `/untick-next`.
- No new storage: it is the same `fixed_cost_paid` row, keyed by the month, as this month's tick (`63-fixed-costs-matched.md`). When next
  month becomes this month the tick is that month's tick (paid by hand), and editing the fixed cost never loses it. A forecast or a range of
  `chargesToCome` that reads that month sees it paid, so the charge no longer counts as to come (the money left already).
- `FixedCostService.nextMonths(scope)` says, per running fixed cost with a charge next month, the expected date and whether next month is
  ticked, matched or open. Read only; a page read writes nothing.
- A tick beats a link, as for this month. When a payment already matched next month's occurrence (the window of a charge due in the first
  week begins in the last days of this month) the row says so and offers no tick: nothing is left to tick. `untickNext` is offered only for
  a month the owner ticked; the service method also handles a matched month (it keeps the link with an untick, as `untick` does), but no
  page offers it yet.
- Refused with `NO_CHARGE_NEXT_MONTH` when next month has no charge (a yearly one in another month, one that ends before it); `PAUSED` and
  `ENDED` as for this month.

## The "next-month view"

The issue asks for a next-month view of the fixed costs page. Next month's state is a line of each running row, and the date is the row's
existing *next due*, instead of a second list of the same fixed costs: the page stays one list with the number first. A separate
next-month section would repeat every monthly fixed cost.

## Left out

Choosing a payment for next month (#68 is this month only) and ticking months further ahead.
