# 229: propose transfers by the counterparty name when the IBAN is unknown

Left out of #148 (`148-hand-pairing-and-proposals.md`).

## The gap

An own account that has no IBAN in the dashboard (a manual or CSV account) is on the other side of a move whose row carries its real IBAN.
`recognise()` reads that IBAN as somebody else's, and `proposals()` only offered rows with no IBAN at all, so the move was neither
recognised nor proposed: spending on one side, income on the other.

## What was decided

- **A proposal, never a recognition.** `recognise()`, `pairable` and `evidence` are unchanged: a name is weaker evidence than an IBAN
  (decision 96). Nothing counts differently until the owner confirms (`pairProposal`, unchanged).
- **The name.** `coalesce(clean_counterparty, counterparty_name)` against `account.name`, both folded with `SearchText.fold`, trimmed, inner
  white space collapsed. The whole text must be equal, not contains; a blank name never matches; a folded name that two accounts share
  (archived ones too) names none, like an ambiguous IBAN.
- **Three kinds of candidate row**, worked out per row (`TransferService.candidate`) for `proposals()` and `inProposals()` alike:
  (a) no IBAN, not a transfer: names nothing (the #148 rule, a name on it is not looked at); (b) an IBAN that is none of the owner's, plus
  a name that names one account that has no IBAN: names that account; (c) a recognised one-sided transfer (`is_transfer = 1`, no partner,
  no choice) whose IBAN is another account's: names that account. Case (c) is needed because in the gap the other row usually carries the
  first account's IBAN and is already a one-sided transfer.
- **One shared rule.** `proposable` (decision 228) now also requires that a side that names an account names the other side's account, and
  that either both rows are (a) or at least one is (b). So an (a) row is never proposed with a (c) row (recognition decides that), and two
  (c) rows are never proposed (recognition pairs them).
- **A name only counts for an account without an IBAN.** An IBAN that differs from the account's own is real evidence that it is another account.
- **Still streaming, nothing stored, nothing logged.** The account map is read once per call; `inProposals` keeps its per-row neighbour
  query, widened to the same kinds. No migration.

## Left out

Filed as separate issues: narrowing the no-IBAN rule when the name names a third account, extra names per account, showing why a pair was
proposed, a by-name proposal in the demo data.
