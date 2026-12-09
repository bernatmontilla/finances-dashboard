# 563: name the assumed debt months on the wealth page

Left out of #287. A debt's account page names the months that took the monthly payment of the terms because no payment was linked
(*assumed*). The wealth page's interest figures follow the same links, so it names them too: the interest it shows is never silently
based on a guess.

## What the owner sees

In *Details per debt* on the wealth page, under the interest lines of a debt that has at least one linked payment and at least one
assumed month: "No payment linked for 2027-03, 2027-04: the monthly payment of the terms is assumed for each of these months." With more
than 12, the newest 12 are named and the rest counted ("and N earlier months"), as on the account page, with the same messages
(`debt.assumed`, `debt.assumedMore`). A debt without an assumed month shows nothing; the page note of #287 is unchanged.

## Decisions

- The months come from `DebtSchedule.assumedMonths` with the same balances, terms and links as the account page and `debtItem`, so the
  two pages cannot name different months. `NetWorthService.Wealth` gets `debtsAssumed` (debt account id to months, only for debts that
  have any); `DebtTotal` and `DebtSchedule` are unchanged.
- Net worth, the chart and every total keep the entered balances (#287 answer 3); this adds a line of text only.
- No migration, no new setting, no export change.
