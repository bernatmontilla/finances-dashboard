# 688: one confirmed flow hides at most one own row

Follow-up of #279 / #646 (PR #687). `InvestmentFlowProposals` leaves an unpaired own row of an investment account out of the proposals
when a flow made from another account's row stands for the same money. That match was never used up and ignored whether the flow's source
row was paired, so one confirmed flow could hide a second, separate deposit of the same amount (the amount put in came out too low).

## Decisions

- A flow made from another account's row stands for an own row only while that source row is unpaired (`t.transfer_with is null` in
  `FLOWS_FROM_OTHER_ACCOUNTS`). A paired source row's pair is already the own row that covers the money, and the pair is not proposed.
- Each flow hides at most one own row, each own row is hidden by at most one flow. Candidates: unpaired own rows of the same account with
  the same signed amount within `MATCH_DAYS` (7) days of the flow date, both ends included.
- The matching is deterministic and made once per `all()` call, before the transfers are walked: flows in order of flow date, then id; each
  flow takes the candidate closest in days, then booked earlier, then with the lower transaction id.
- Nothing is written: "hides" only leaves a row out of the proposals. No constant, no migration, no template or text change.
- The tests of #687 stay as they are; the new ones are in `InvestmentFlowProposalsTest`.

## Notes

- `InvestmentFlowProposals.MATCH_DAYS` (7, public, already used by the matching of typed flows) is the window, the same value as
  `FixedCostService.MATCH_DAYS`; no new constant.
- The spec says an own row "5 days after the flow" pairs with the source row. `TransferService.PAIR_DAYS` is 4, so the test of the pairing
  edge uses exactly 4 days; a row 5 to 7 days after is unpaired and is the case the flow hides (one of them).
- Rejected own rows and own rows that already have a flow are still candidates, as before (`OWN_UNPAIRED` is "whatever the owner answered").
