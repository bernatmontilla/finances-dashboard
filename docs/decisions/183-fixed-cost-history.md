# 183: Payment history per fixed cost on the fixed costs page

Left out of #69 (back-fill). The links of past months existed, but the page showed only this month.

## What the page shows

In the menu of each fixed cost (running, paused and ended) a fold *Past months (N)* lists, newest first, the charges of the twelve months
before this one: the expected date and one word, and for a charge a transaction paid, its booking date and amount as a link to it.

| Word | When |
|---|---|
| paid by a transaction | a transaction is linked to it (and the owner did not untick it), or a charge of the counterparty arrived in its window (issue #384), at the price it had |
| marked as paid | the owner ticked it |
| skipped | the owner skipped it |
| no payment found | the cost has a counterparty, its window (7 days after the expected date) closed and nothing paid it, or the owner unticked it |
| payment still expected | the same, but the window is still open |
| not marked as paid | the cost has no counterparty, so nothing can be matched and nobody ticked it: nothing says it was not paid |

## How it is worked out

`FixedCostService.history(scope)` uses the order of rules of `standing` (tick, skip, link not unticked, arrived charge), so the history and
this month's state cannot disagree. It reads the stored ticks, unticks, skips and links of the scope once each, and the transactions once per
fixed cost that has a counterparty and an open month, with `chargesBetween` (as `matchPayments`, #69): a page read stays cheap on the small
machine and writes nothing. Nothing is stored: a history is a view of what is already stored.

## What is left out of it

- Months before the first charge.
- A month whose window closed before the fixed cost was entered (`created_at`) and about which nothing is stored: an old first charge date
  is entered as it is (`missing()` leaves those out too), so listing every old month as missing would be a lie. A tick, a link or an arrived
  charge in such a month is listed.
- Months after the month a paused fixed cost was paused in. An ended fixed cost lists what its schedule charged.
- Months a fixed cost was paused in, once it has been resumed: only the moment of the latest pause is stored, so after a resume those months
  read as *no payment found* unless something is stored for them. A pause history would be needed to leave them out.
- Charges older than twelve months, and the amounts of months with no payment.

No migration, no export change, no headline or flag change.
