# 279: deposits and withdrawals of an investment account taken from transactions

Part of the M8 bundle #646. Second slice of #124 (see `124-investment-put-in.md`). The owner's answer (planning round 5, item 14,
`plan-round-5.md`, repeated on the issue): proposed flows the owner confirms, like the income-source proposals (#167), each linked to
its transaction, so a flow typed by hand and a derived one never count the same money twice. Everything below the line is what that
answer left open and what was assumed (also posted on the issue).

## What is proposed

A **booked transfer** (as `TransferService` decides, `is_transfer = 1`) between an investment account and another own account:

- a row **of the investment account itself**: the flow is the row's amount as it is (money in: a deposit, money out: a withdrawal);
- an **unpaired row of another account** whose counterparty IBAN is the investment account's IBAN (the investment account has no
  transactions of its own, the case the issue names): the flow is the row's amount turned round (it left the other account: a deposit).

A paired transfer is proposed once, from the investment account's own row, and not at all when the other side, an account that is not an
investment account, already backs a flow (a flow confirmed from the other side before this one arrived). A transfer between two investment accounts, paired or not, is proposed on each
account by that account's own row only (a withdrawal on one, a deposit on the other): one transaction backs at most one flow. An archived account, a bookkeeping account, or an IBAN two
investment accounts share gets none. Spending and income are never proposed. Known limit: a flow confirmed from the investment
account's own row stays if the pair later breaks (the other row then shows up on the investment IBAN as an unpaired transfer and is
proposed too, and the owner answers it).

Proposals are **worked out when read and stored nowhere** (the transfer proposals of #148 do the same), so a sync, an import or a
restore never writes them (hard rule 10). A flow is made only by the owner's answer.

## The owner's three answers

- **Count it** (`InvestmentFlowProposals.confirm`): a new flow dated the booking day, signed, linked to the transaction
  (`investment_flow.transaction_id`). When a flow typed by hand looks like the same money (same signed amount, dated at most
  `MATCH_DAYS` = 7 days from the booking day, not linked yet) the plain answer is **refused** (`MATCHING_FLOW`): the page offers
  *Yes, it is the same* for each such flow, and *It is another one: count it* to confirm anyway (`separate`). That is the one place two
  flows for equal money are possible, and the owner chose it. Seven days rather than the four of transfer pairs: the owner types the date.
- **Yes, it is the same** (`link`): sets `transaction_id` on the typed flow, nothing else about it changes (amount, date, entered-at).
  Only a flow offered as a match can be linked.
- **Not a deposit or withdrawal** (`reject`): `investment_flow_rejection(transaction_id)`; owner-entered data, never deleted by a sync,
  import, restore or migration (hard rule 10); the owner takes it back on the account page.

A flow linked to a transaction can still be corrected or removed by hand (it is the owner's record); removing it makes the transfer
proposed again.

## Data

Migration `V67__investment_flow_transactions.sql` (the next free number on `main` when the branch was cut; a later duplicate takes the
next one): a nullable `transaction_id` on `investment_flow` with a partial unique index (one transaction backs at most one flow), and
the table `investment_flow_rejection`. Existing rows keep their meaning (typed by hand); an older backup restores as before (only
columns and a table are added) and a restored copy of the same data stores nothing twice.

## Export (contract `data-export-csv.md`, additive)

`investment_flows.csv` gets the column `transaction_id` at the end; a new last entry `investment_flow_rejections.csv`
(`transaction_id`, `rejected_at`). The tests that count the zip's entries from the end, and the three lists of entries, now list it: the
spec changes that behaviour (rule 3).

## Review round (CI review of the first version)

- **Both sides unpaired is one proposal.** When a transfer's two rows are more than `PAIR_DAYS` apart, neither is paired. The row of the
  other account that names the investment IBAN is then not proposed if the investment account has its own unpaired transfer row of the same
  signed amount within `MATCH_DAYS` (whatever the owner answered to it, rejection included); the own row is the proposal. So confirming
  one can never leave the other to be counted a second time. Chosen over matching linked flows because it needs no new warning state.
- **The other order (second round).** The other account's row is confirmed first, and the investment account's own row arrives more than
  `PAIR_DAYS` later, so it stays unpaired. An unpaired own row is not proposed when a flow made from a row of another account (the flow's
  transaction belongs to a different account than the flow) has the same signed amount within `MATCH_DAYS`. A flow made from an own row
  does not hide the next own row, so two real deposits of the same amount stay two proposals.
- **Side effect, accepted:** one own row hides every other-account row of the same amount within 7 days, and a confirmed flow from another
  account's row hides a later own row of that amount within 7 days, so a second real deposit of the same amount inside a week is not
  proposed; the owner types it by hand.
- **Two confirms at once** answer `PROPOSAL_NOT_OPEN`: `InvestmentService.addLinkedFlow` tells the unique-index violation by the SQLite
  error code 19 (Spring does not translate it for this driver: SQL state null), not by exception class.
- **`undoRejection`** checks the account with `requireEditable` first, so an archived account refuses a direct POST.

## Not built

- A derived flow is not created without the owner's confirmation (the owner's answer says confirm).
- A proposal does not change the value, the gain or the chart until confirmed; the gain keeps its age rules from #124.
- Demo data (test scope) gets one marked transfer to the investments account so the page shows a proposal.
