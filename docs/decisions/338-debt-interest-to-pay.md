# 338: interest still to pay on the wealth page

- The figure is the sum of `Projection.interestToPay` of the debts that have a payoff month (a debt with nothing owed adds 0).
  A debt with no balance, no terms, or a plan that never ends (the monthly amount does not cover the interest, a pause with no
  end, more than 35 years) has no figure and is left out, so the sum is never taken for the sum of all debts: "Over 1 of 2 debt
  accounts" says so, and the debts left out are the ones already named under *Debt-free in*.
- No debt with an end: no figure, never 0. A sum that does not fit a `long` is "too large".
- Its age and stale mark are the debt section's: it rests on the same newest balances.
