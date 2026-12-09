# 611: the proposals page says why a pair was proposed

Left out of #229 (`229-proposals-by-name.md`).

- **What is said.** `TransferProposal` carries a `Basis`: what each side says about the other side's account, as `Evidence`: `NAME` (its
  counterparty name is the whole name of that account: a unknown-IBAN row of #229, or a no-IBAN row of #609), `IBAN` (a recognised one-sided
  transfer whose IBAN is that account's, #229 case c) or `NOTHING`. It is worked out from the same `Cand`s `proposable` judged, so the reason
  can never disagree with the rule.
- **On the page.** One muted sentence per side that says something ("The name on the outgoing row says Savings."), or one sentence when neither
  does ("Neither row shows an IBAN or a name of an account; only the amount and the dates match."). Only the account name is shown, never an
  IBAN or the counterparty name as typed. Text in `messages.properties`; no new script.
- **Rejected pairs** have no basis (`null`) and show no sentence: they are not worked out again; `Propose again` brings the pair back with a basis.
- **Not stored, not logged.** Read time only; no migration. `ProposalView` gets a list of message key and account.
