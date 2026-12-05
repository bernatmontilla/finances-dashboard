# 227: pair a row of a recognised pair with another row in one step

Left out of #148 (`148-hand-pairing-and-proposals.md`, which made the owner free such a row with *Not a transfer* first). Part of the bundle #549.

## What was decided

- **Which rows.** The row the owner is on (`pairByHand(id, other)`, first argument) may sit in a pair the dashboard recognised itself.
  The other row must still be free. A pair the owner made by hand is never taken apart in passing: either row in one is refused with
  `IN_PAIR`, as before, and the owner frees it with *Not a transfer* or *Let the dashboard decide* first. A recognised pair has no row in
  `transfer_choice`; a hand pair has one for each side, which is how the two are told apart (`Side.handPaired`).
- **What happens to the old partner.** It is freed (`is_transfer = 0`, `transfer_with = null`) and `TransferService.recognise()` runs
  again after the pair is stored, so it is decided by the rules as any row without a choice is: a one-sided transfer when it names an
  own account, a pair with some other row when one fits, otherwise a normal row. It gets no choice of the owner, because the owner said
  nothing about it.
- **The unique index on `transfer_with`.** Both pointers of the old pair are released before any new pointer is written, inside the one
  transaction whose first statement is a write (as in #148). Nothing is stored when it refuses.
- **Freeing is as strict as *Not a transfer*.** The freed row shows a category again; if it carries a hand choice or split part of another
  scope than its account's the re-pair is refused with `SCOPE_CHOICE` and the rows are listed (#531, #503). The text of that message now ends
  "and then try again" instead of "and then choose Not a transfer", because two actions raise it.
- **Candidates.** A row in a recognised pair now has candidates (the free rows that fit, never its own partner); a row in a hand pair has
  none, as before. A candidate row is still only offered when it is free.
- **Proposals keep their old strictness.** Confirming a proposal calls the new `pairProposal`, which refuses a row that sits in any pair
  now (a stale page), so a click on an old proposal never ends a pair the owner did not see.
- **The page** says, above the candidates of a row in a recognised pair, that pairing ends the pair and that its other row is looked at
  again. No new button, no script.
- **Log**: "Paired two transactions by hand, in place of a recognised pair": the fact only (hard rule 11).

## Differences from the spec and from earlier tests

Two assertions of `TransferServiceTest` named the behaviour this issue changes and were rewritten: a row in a recognised pair has
candidates now (was "has none"), and pairing a row of a recognised pair with a row that does not fit is `NOT_A_CANDIDATE` (was `IN_PAIR`).
The `IN_PAIR` cases that remain (the other row in a pair, either row in a hand pair) are asserted as before.
