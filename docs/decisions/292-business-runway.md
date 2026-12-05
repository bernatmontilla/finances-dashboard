# 292: business runway

Decided by the owner (planning round 5, `docs/decisions/plan-round-5.md`, item 17):

- **Numerator**: *Business available* (the after-tax amount minus the open business reservations), as the headline has it, with its
  age and stale parts shown beside the figure (hard rule 9). Without an after-tax source there is no business runway and the card is absent.
- **Payments counted**: booked incoming rows of the private accounts whose counterparty IBAN is an own IBAN of scope business (an
  account's, or an entry of the own-IBAN list that no private account has: the same list #296 uses, now one constant in `IncomeService`).
  Transfer marks do not matter, the bookkeeping account is left out, outgoing rows are not payments.
- **Average**: the same as the private runway: the full months before this month, at most twelve, never before the history starts;
  a month without a payment is zero. The figure is `Runway.of`, rounded down to a tenth. No payment at all gives no figure (nothing
  to divide by), never infinity.
- **Age of the payments**: the rows come from the private accounts, so the card shows the same line as the income page: read from
  transactions, as current as the latest delivery, with the stale mark when one of those accounts is stale.
- It is a separate figure, never added to the private runway (invariant 1: the two numbers are never combined).
