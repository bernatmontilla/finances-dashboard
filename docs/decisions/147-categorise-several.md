# 147: categorise several inbox rows of one counterparty at once

## What was decided

- **A page per counterparty, not boxes in the inbox.** `GET /review/counterparty/{id}?page=N` lists the inbox rows of the counterparty of row `{id}`,
  all ticked, in one `<form method="post">`: the owner unticks the exceptions, picks one category and taps *Set*. The inbox has one form per row and
  mixes counterparties, and forms cannot nest; one page keeps one form, one select and one button without a script (the guard test forbids any).
  Each row is a `<label>` around its checkbox, so the whole row is the tap target (2.75 rem).
- **"Same counterparty"** = the same `RuleMatcher.fold` of the shown counterparty (never empty) on an account of the same scope, read from the inbox
  (`TransactionService.REVIEW_INBOX_WHERE`, unchanged) in batches outside a write transaction. The IBAN is not part of it: an IBAN match is what a rule
  is for. A source row without a counterparty or not in the inbox is a 404.
- **At most `PAGE_SIZE` (50) rows**, newest first (`booking_date desc, id desc`); the page says when there are more, and the rest shows after a set.
- **All or nothing, checked first.** `CategoryService.setHandForCounterparty` refuses with nothing stored: an unknown, archived or wrong-scope category,
  no row ticked (`NOTHING_CHOSEN`), more than 50 (`TOO_MANY_CHOSEN`), an unknown row (`NOT_FOUND`, a 404), a transfer (`TRANSFER`), a row of another
  counterparty or scope (`NOT_SAME_COUNTERPARTY`). A refusal re-renders the page with the rows ticked as posted and the category kept.
- **A row that left the inbox since the page was shown is left alone and not counted** (hard rule 10): each insert is `insert ... select ... where
  REVIEW_INBOX_WHERE`, in one short transaction. The result is the number of rows that were set; the notice (`/review?page=N&set=K#set`) says it.
- **No rule, no offer, the rules are not run.** The rows are ordinary hand choices (`transaction_category`), so backup, restore and the CSV export need
  no change. The log line holds a count only.
- **Transfers are left out of the group** (a transfer has no category, #96), so one transfer of a counterparty does not make the whole page refuse. A
  transfer id that is posted anyway is refused.

## Differences from the spec

- The spec said the write deletes the skip and no-category marks of each row, as `setHand` does. A row in the inbox has neither mark (the inbox
  excludes both), and the guard leaves any other row alone, so there is nothing to delete and `setHand` was not touched or refactored.
- The spec left it open whether to reuse a reason for an empty or oversized selection: two new reasons, `NOTHING_CHOSEN` and `TOO_MANY_CHOSEN`,
  because their messages differ.
- Transfers are left out of the group (above); the spec did not say.

## Left out

Several counterparties at once (#260), "leave uncategorised" for several rows (#261), the same selection on `/transactions` (#262), a count per
counterparty on each inbox row (#263).

## Contracts

No migration, table, property or backup change. The two sources, the CSV formats and the release assets are untouched.
