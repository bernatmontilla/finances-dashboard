# 140: The proposed account on the proposal row

The proposal row shows `Account: <name>` when confirming would preselect an account (#73): all charges of the run on one account that is
in use. Nothing is shown otherwise (several accounts, an archived one).

- One rule only: `FixedCostProposalService.proposedAccounts()` answers it for every open proposal (one query over the charges, then one account lookup per distinct account), and `proposedAccount(id)`
  reads it from there, so the row and the add form cannot disagree.
- Read only; the account is a value in the form and the posted value still wins (#73).
