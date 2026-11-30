# 73: Fixed cost proposals propose the account

Confirming a proposal fills in the add form; it now also selects the account the charges were booked on
(`FixedCostProposalService.proposedAccount`, used by `FixedCostsController.newForm`).

- **Worked out when read, not stored.** The run's transactions are already in `fixed_cost_proposal_charge`, so
  the account comes from a join when the form opens. No migration; `detect()` and `store()` are unchanged.
- **One account or none.** A fixed cost with an account matches only charges on that account. If the run's
  charges are on two accounts, one account would silently miss the others, so the field stays blank (today's
  behaviour, which matches more broadly).
- **Never an archived account.** `FixedCostService.checkAccount` refuses it (`ACCOUNT_ARCHIVED`), so
  proposing it would make the confirmation fail; blank instead.
- Scope needs no check: proposal groups are per scope already.
- The inner join ignores a charge whose transaction is gone, as `charges()` does. In practice the foreign key
  on `fixed_cost_proposal_charge.transaction_id` keeps a referenced transaction from being deleted, so that
  case is defensive only and has no test.
- The account is only a value in the form: posting is the unchanged `create` (`checkAccount`, `matchPayments`),
  and the posted value wins. Reading changes no row and logs nothing.
- Not done: showing the proposed account on the proposal row, and proposing an account for split charges
  (filed as follow-ups).
