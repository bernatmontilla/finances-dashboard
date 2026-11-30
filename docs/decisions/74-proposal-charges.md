# 74: the charges of a fixed cost proposal

- `FixedCostProposalService.charges()` reads the charges of all open proposals in one query (`fixed_cost_proposal_charge` joined to
  `transactions` and `account`), newest first. It writes nothing; `detect()` stays the only writer.
- Date and amount are those of the transaction as it is now, so a bank correction shows at once. The amount is shown positive (the sign
  flip only; no sum). It is a booked past fact with its booking date beside it, so it is not stale (hard rule 9, as in #71).
- The account name is shown with each charge (beyond the date and amount the issue asks for): it is what tells two proposals of the
  same counterparty apart (ROADMAP, M2 findings). Archived accounts are included.
- The list is a collapsed `<details>` (a run can hold about 25 charges); no script.
- A charge cannot outlive its transaction (foreign key), so there is no "transaction gone" case and no test for one.
- Left out: link to the transaction (#131), counterparty IBAN on the row (#132), exclude single charges (#133).
