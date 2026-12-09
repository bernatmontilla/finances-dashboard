# 480: the forecast adds a fixed cost from an uncounted account to a counted account as money coming in

Part of bundle #634 (M8). Left out of #453.

## Problem

A fixed cost of an account the forecast does not count (savings, for example) that is paid to an account it counts raised the counted
total, but the forecast skipped it like every fixed cost of an uncounted account, so the lowest expected balance came out too low.

## Decision

- Same evidence as #453: `FixedCostService.transfersWithin(counted)`, the counterparty IBAN is that of a counted account and not the
  IBAN of the fixed cost's own account. No new rule for what is a transfer and no setting.
- Such a charge becomes a `Forecast.Kind.TRANSFER_IN` event of its full, positive amount, on its day, with the fixed
  cost's name; the same status rules as every charge (`chargesToCome`: paid, skipped, paused and ended ones give none).
- A charge whose date has passed gives no event (review in CI): the payment is judged only from the uncounted account's own rows, so a credit
  that is booked on the counted account but unseen on the other side (manual balance, stale, booked later) would be counted twice. A late
  one therefore adds nothing; the forecast can only be too low then, never too high.
- New kind, last in the enum so existing lines keep their order; the page shows it as *Transfer in* (`forecast.kind.transfer_in`), so it
  is not read as income (which has sources) or as a fixed cost. The sentence `forecast.assumed.fixedCosts` says so.
- Only a fixed cost with an account, of an **active** account that is not counted. A fixed cost with no account stays left out
  (decision 453: it is internal to the counted total or comes into it, and nothing says which), and so does one of an archived account:
  the account is closed, so nothing is assumed to arrive from it.
- It is not in the list of charges a budget takes out of its spread: it is not spending.
- A fixed cost between two uncounted accounts, or from a counted account to an uncounted one, is unchanged (#422, #453).

## Compatibility

No migration, no changed assertion, no change to a contract, the backup or the data folder.
