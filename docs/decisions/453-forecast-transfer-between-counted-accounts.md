# 453: The forecast leaves out a fixed cost that moves money between two counted accounts

Found by the risk-checker on #451 (follow-up of #422).

## Problem

`ForecastService.fixedCostEvents` subtracted every running private fixed cost. A fixed cost that only moves money from one counted
account to another counted account does not change the counted total, yet the forecast lowered it every month.

## Decision

- "Counted" is what the forecast already counts: `HeadlineService.PrivateNumber.counted()`, the active private accounts of kind
  `CURRENT`, whose balances make the start balance. No new rule, no setting.
- `FixedCostService.transfersWithin(Set<Long> accountIds)`: the ids of the fixed costs whose counterparty IBAN (compact, upper case) is
  the IBAN of one of those accounts and not the IBAN of the fixed cost's own account. The IBAN is the only evidence, as in decision
  422. An account without an IBAN never matches. Worked out on read, nothing stored.
- `ForecastService.fixedCostEvents` gives such a charge no `FIXED_COST` event and leaves it out of the returned list, so it takes
  nothing out of a budget's spread either (already so for every `transferCosts()` charge).
- A fixed cost with no account that is paid to a counted account is left out too: it is internal to the counted total or comes into it.
- A transfer to an own IBAN that is not counted (savings, investment, debt, business, archived, an `own_iban` entry) still leaves the
  counted total and keeps its full event; decision 422 is unchanged for that case.
- `transferCosts()`, `committed()` and the fixed-costs and budgets pages are unchanged.

Note: the issue's example (a private current account to the private *savings* account) is not affected, because a savings account is
not counted. It keeps its event; the existing test for it passes unchanged.

## Left out

Money coming into the counted total from an uncounted account (#480), a note on the page that a transfer was left out (#481),
transfers recognised by name or by hand (#482).

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.
