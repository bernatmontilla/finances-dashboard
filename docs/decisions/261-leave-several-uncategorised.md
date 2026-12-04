# 261: leave several inbox rows uncategorised at once

## What and why

The counterparty page of the review inbox (#147) has a second button, *Leave the ticked uncategorised*, in the same form: it writes the
skip mark of the inbox's per-row *Leave uncategorised* (#92, `transaction_review_skip`) on every ticked row. No category, no rule.

## Decisions

- **Same page, same form, no new page.** The button has `formnovalidate` (the category select is `required`) and `th:formaction`
  `/review/counterparty/{id}/skip`. No script.
- **Same checks as #147, all or nothing** (`CategoryService.chosenOfGroup`, now shared with `setHandForCounterparty`, whose behaviour is
  unchanged): nothing ticked, too many, an unknown row, a transfer, a row of another counterparty or scope. No category is checked.
- **The write is guarded like #147's:** one `insert ... select ... where` per id over `is_transfer = 0` and `INBOX_LISTED_WHERE`, `on conflict
  do nothing`. A row that left the inbox since the page was shown is left alone and not counted (hard rule 10).
- **Result:** redirect to `/review?page=N&left=K#left`; the notice (`review.left.done`) counts the rows. Each row is put back from its own
  transaction page, as with the per-row button; no group undo here.
- **Changed text:** `review.several.intro` now also names the second action (the spec changes it; no test asserted the old words).

## Left out

*Leave uncategorised* for rows of several counterparties at once (goes with #260's selection); a one-step undo of a group skip.
