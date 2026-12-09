# 609: a no-IBAN row whose name names a third own account is proposed only with that account

Changes the #148 rule (`148-hand-pairing-and-proposals.md`); left out of #229 (`229-proposals-by-name.md`), whose "a name on it is not looked at"
for rows without an IBAN no longer holds.

- **Before.** A booked row with no counterparty IBAN was proposed with any matching row (opposite amount, near in time, another account), whatever
  its name. A row named "Wallet" on Everyday was offered Savings as the other side even though its name says where the money went.
- **Now.** `TransferService.candidate` reads the name of a no-IBAN row (clean name, else delivered name) with the #229 rule: the whole name,
  folded, trimmed, white space collapsed, equal to exactly one own account's name (a name two accounts share names none; archived accounts
  count). When that account is not the row's own, the row *names* it, and `proposable` then proposes it only with a row of that account. The
  kind stays "none" (still no evidence, still never recognised): only the other side is narrowed.
- **What does not narrow:** no name, a name that is no account's, a shared name, and the name of the row's own account (it says nothing about the
  other side). So the cases of #148 where names are free text stay proposed as before (`twoRowsWithoutAnIbanAreStillProposedWhateverTheirNames`).
- **Both sides.** Outgoing and incoming row are judged alike, in `proposals()` and `inProposals()` (one shared `proposable`).
- **Changed tests.** None of the existing assertions changed; four tests were added for the narrowing.
