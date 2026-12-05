# 133: Exclude single charges from a fixed cost proposal by hand

Left out of #74 (`74-proposal-charges.md`). A run of charges that repeat can hold a charge that does not belong (a second payment of the same
price a few days after the real one, a refund-and-charge): the proposal then has the wrong first date, newest amount or charge count, and
before this the only answers were to add it as it was or to reject the whole counterparty.

## What the owner does

Each charge in a proposal's list (*The charges*) has *Not part of it*. `POST /fixed-costs/proposals/{id}/charges/{transaction}/exclude` leaves
that transaction out of every proposal and works the proposals out again at once (`FixedCostProposalService.detect()`, as `undoRejection`
does), so the page shows the run found without it: the proposal keeps its id, and when too few charges are left it goes. A fold *Charges left
out of proposals (N)* lists each left-out charge as it is now (date as a link to the transaction, amount, counterparty, account) with *Count it
again* (`POST /fixed-costs/exclusions/{transaction}/undo`), which brings the charge, and its proposal, back.

Refused: a proposal that is not open (`PROPOSAL_NOT_OPEN`), a transaction that is not one of its charges (`CHARGE_NOT_IN_PROPOSAL`, so a stale
form changes nothing), an undo with no exclusion (`EXCLUSION_NOT_FOUND`).

## Storage (migration V42)

`fixed_cost_proposal_exclusion (transaction_id primary key, excluded_at)`. Owner data (hard rule 10): only `includeAgain` deletes a row, never
detection, a sync, an import or a migration; `detect()` only reads it (`read` skips excluded transactions). It goes with its transaction
(`on delete cascade`, which no booked charge ever triggers: the one delete of a transaction removes pending bank rows only). An exclusion is
about the transaction, not about one proposal: a charge is one payment, and a payment that is not a fixed cost's charge is not one in another
run either.

A fixed cost that the owner adds from the proposal matches by its own rules (`63-fixed-costs-matched.md`): excluding hides a charge from
*proposals* only, it never unlinks a payment.

## Export (data export CSV, version 1)

A new last file `fixed_cost_proposal_exclusions.csv` (`transaction_id`, `excluded_at`, ordered by transaction) after `advance_settlements.csv`:
the zip now has 38 entries and the first 37 are unchanged (`docs/contracts/data-export-csv.md`). The existing tests that pinned the entry
count at 37 and the last entries of the zip say 38 and name the new file: the spec changes that behaviour. The backup is the whole
database; an older backup restores and migrates to V42 with no exclusion.

## Left out

Excluding a charge that is not in a proposal's run (nothing shows it), and excluding several charges at once.
