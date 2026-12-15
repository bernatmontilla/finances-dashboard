# 744: back to To do after a split or a transfer mark

Part of M11. The pattern is the one of #743 (`docs/decisions/743-answer-in-to-do.md`): same routes, same
fields, the marker `from=todo`, no new POST route and no service change.

## What was decided

- **The marker is `from=todo` plus `at=<position>`** on the card's three links to the transaction page
  (*It is a transfer*, *Split it*, *Open the transaction* of a transfer row). `at` is read with
  `TransactionViews.pageNumber`, so anything that is not a number, or is negative, is 0; a redirect to
  To do is only ever built from that number (`/review?view=one&at=N&done=ID`), so there is no open
  redirect. Any other `from` value is no marker. On `/transactions/{id}` the name `from` does not clash
  with the list's date filter: only the list routes bind it, the detail routes read it from the request.
- **Where a post returns** with `from=todo`: a split goes to the same position (it leaves the inbox, so
  the next row now stands there); marking a transfer, by *Mark as transfer* or by pairing with a
  candidate, goes to position + 1 (a transfer row stays in the inbox, `REVIEW_INBOX_WHERE` has no
  `is_transfer` condition, so the same position would show it again). Every other post of the page
  (note, category, *Not a transfer*, *Undo*, removing a split …) stays on the transaction page; its
  redirect carries `from=todo&at=N` like it carries `back` (#137), so a later split or mark still returns.
- **Refusals stay where they were**: a refused split shows the split form, a refused transfer shows the
  transaction page with its error; both keep `from` and `at` in their hidden fields.
- **`from=todo` wins over `back`.** The card's links never send `back`.
- **Back link and Cancel.** The transaction page says *Back to To do* (`/review?view=one&at=N`); the
  split form's back link and *Cancel* lead to the transaction page with `from` and `at` kept.
- **The status line** of the card says what was stored: `…: split` for a row with a split and
  `…: marked as a transfer` for a transfer row, checked after the hand, none and skipped lines. No rule
  is offered on either.
- A GET still stores nothing. No figure changes.

## Left out

- Returning to the To do list view (#775) and doing the split or mark on the card itself (#776).
