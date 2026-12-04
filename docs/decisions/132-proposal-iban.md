# 132: The counterparty IBAN on the proposal row

The proposal row on the fixed costs page shows `IBAN <iban>` in its detail line when the proposal has one (`FixedCostProposal.counterpartyIban`,
null for a counterparty without one: nothing is shown then, no placeholder).

- It is the IBAN the proposal was grouped on, the same one the add form prefills, so the owner sees what confirming would store.
- A counterparty IBAN is the other party's, not the owner's own. It is shown on this page only, never logged and never in a notification
  (hard rules 7 and 11).
- Read only; no number changes.
