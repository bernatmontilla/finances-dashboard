# 288: the monthly debt payment as a fixed cost, linked from the debt page

Follow-up of #125. Nothing in the issue said how the two are tied, so this is what was decided (and may be changed in a planning round).

- **A link, stored.** New table `debt_fixed_cost (account_id, fixed_cost_id, linked_at)` (migration V49): at most one fixed cost per debt and one
  debt per fixed cost. It is written only from the owner's form. When the owner removes the fixed cost the row goes with it (`on delete
  cascade`): a link to nothing is no use, and it is the owner's own removal. An ended or paused fixed cost keeps its link.
- **The debt's page offers it.** When the terms have a monthly payment in force today (not a pause, not a rate that starts later) and no
  fixed cost is linked, the page has *Add the monthly payment as a fixed cost*. It opens the ordinary new-fixed-cost form filled in with the
  debt's name and scope, the payment, a monthly rhythm, the lender (or the debt account's own IBAN) and the first of next month as the first
  due day (a guess the owner corrects). **Opening the form stores nothing**; saving it makes the fixed cost and the link.
- **Linked, the page shows** the fixed cost's name and amount as a link to its row on the fixed costs page. The fixed cost **does not follow the
  terms**: when the monthly payment in force differs from the fixed cost's amount the page says what the terms say, and the owner changes
  the fixed cost there. No amount is changed behind the owner's back (hard rule 10).
- **No double counting.** The fixed cost matches the booked payment like any fixed cost; the debt payment links of #287 take the same
  transaction as a payment of the debt. Neither changes the other and the debt figures still follow the terms and the linked payments only.
- **Export.** `debt_fixed_costs.csv`, added at the end of the zip (the contract allows only that), with the ids and the names of both. The
  tests that count entries from the end of the zip moved by one; no assertion about what a file holds changed.
