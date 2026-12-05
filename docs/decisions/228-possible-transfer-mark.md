# 228: a possible-transfer mark on the rows of the transactions list

Left out of #148 (`148-hand-pairing-and-proposals.md`). Part of the bundle #549.

## What was decided

- **A word and a link, not a colour.** A row that is one side of a current proposal shows *Possible transfer* in the category column, as a
  link to `/transfers/proposals`, in the same chip style as the other small marks (`.pending`). It is shown on the transactions page
  (`/transactions`), which renders the table; the account page does not get it, because the spec names `/transactions` only.
- **The same answer as the proposals page, for the rows of the page only.** `TransferService.inProposals(ids)` takes the ids of one page
  and returns those that are in a proposal. It never reads all transactions (the proposals page does, in two passes): for each row of the
  page that qualifies alone it reads the few rows with the opposite amount within `PAIR_DAYS` (the `transactions_by_date` index) and applies
  the same `proposable` rule that `proposals()` now uses, so the two cannot drift apart; a test compares them on one fixture with every
  exclusion in it, and on 1,200 rows (several chunks of 500).
- **Derived, never stored.** Nothing is written when the list is read (hard rule 10). A rejected pair, a hand pair, a pending row, a row
  with an IBAN and a row of the bookkeeping account carry no mark, because they are not proposed.
- **What the mark does not say.** It carries no amount or name beyond what the row already shows (hard rule 7 does not apply: nothing leaves
  the machine).

## Tests

`TransferServiceTest` (the marked rows are exactly the rows of the proposals; chunks; duplicates and unknown ids) and
`TransfersPagesTest` (marks appear for both sides, not for a lone row, not on the account page; rejecting removes them, undoing brings them
back, pairing removes them for good).
