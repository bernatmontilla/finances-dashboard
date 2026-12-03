# 422: A fixed cost that is a transfer between own accounts is not committed

Follow-up of the review of #392 (#194, committed fixed costs in budgets) and of decision 96 (transfers).

## Problem

A private fixed cost that moves money to the owner's own savings account and has a budgeted category lowered that budget's *left* as
*committed* until it was paid. Once paid it is a transfer (`is_transfer = 1`, decision 96) and is left out of *spent* and the budget went
back up. The forecast likewise took it out of the budget's spread. A transfer is not spending, so the sums disagreed.

## Decision

- `TransferService.ownIbans(JdbcClient)`: the compact, upper-case IBANs of every account (archived and bookkeeping ones, either scope) and of
  every `own_iban` entry. The same set `recognise()` builds for #296; `recognise()` is unchanged.
- `FixedCostService.transferCosts()`: the ids of the fixed costs whose counterparty IBAN is in that set and is not the IBAN of the fixed
  cost's own account (as in `recognise()`). The IBAN is the only evidence, compared compact and upper case; neither the amount nor the name
  counts, and a transaction's `is_transfer` is not used (committed is about a charge that has not arrived yet).
- `committed()` leaves those ids out, so `BudgetService.basis()` follows unchanged.
- `ForecastService.budgetEvents` leaves their charges out of a budget's spread. The `FIXED_COST` event stays at its full amount: the money
  does leave the counted accounts.
- `offeredCategoryOf` adds `t.is_transfer = 0`: nothing is offered from a transfer (a transfer keeps its rule columns).
- Worked out on read, nothing stored. Adding or removing an own IBAN changes the figure on the next read. The stored category stays and the
  owner can still save one (hard rule 10); it simply does not count.

## Left out

Transfers with a name only, or marked as transfers by hand, stay committed. A hint on the fixed-cost form is not added.

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.
