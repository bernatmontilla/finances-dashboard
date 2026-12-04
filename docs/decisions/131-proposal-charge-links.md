# 131: Each charge of a proposal links to its transaction

The charges list of a proposal row (#74) shows each charge's booking date as a link to that transaction's page, `/transactions/{id}`.

- The page needs no new search or filter: the transaction page of M3 exists and shows the row with its note, category and the rest.
  `FixedCostProposalCharge` already carried the transaction id, so only the view record (`ChargeRow`) and the template change.
- Read only: no stored value, no log line, no number changes. A charge whose transaction is gone is not listed (as before).
