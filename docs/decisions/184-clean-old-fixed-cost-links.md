# 184: clean up old fixed-cost links after a counterparty, account or scope change

## Decision
`FixedCostService.update` already dropped the links of this month and later when a field that matching uses changed (#63). It now
also checks the links of earlier months when the scope, the counterparty name, the counterparty IBAN or the account changed (compared
after cleaning). A link whose transaction is no longer on an account of the scope (not `bookkeeping`, archived accounts included; the
fixed cost's own account when it has one) or no longer the counterparty's under the new terms is dropped. `matchPayments()` then
back-fills those months under the new terms (#69), and the freed transactions can match other fixed costs.

## Why these choices
- Only the two tests that do not depend on date or amount are checked again. The amount and the window passed when the link was made, and
  #69 keeps old payments at the old price, so a changed amount, rhythm or first charge date leaves earlier links alone.
- The counterparty test is one private helper (`isCounterparty`) used by `chargesBetween` and by the clean-up, so there is still one
  place that says whose payment a transaction is.
- One read of the earlier links with their transaction and account, tested in memory, then one delete.
- Links are derived data. Ticks, unticks, skips and kept prices are the owner's and are never touched. A link of a month the owner
  unticked stays even when it no longer fits, as for this month and later (#22), so its payment cannot match another fixed cost.
- Only `update` cleans; no sync, import or restore path calls it, and `matchPayments()` still never removes or moves a link.

## Left out
Earlier links after a change of rhythm or a later `first_due`: #375.
