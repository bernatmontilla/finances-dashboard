# 756: the transaction page says first what it is

## Problem
`/transactions/{id}` opened with a bare heading, the amount and a three-row list of date, account and status; at 360 px that list alone filled
most of the first screen, and the category (the thing a person usually came to check) was a form further down. Every section was a bare block.

## Decision
The page follows the form pattern (DESIGN.md *A form*, decision 728): `main.narrow.transaction-page`, an `a.back-link` above everything, one
`section#transaction-summary.card`, then one `.card` per section in the old order and with the old ids.

- The back link keeps decision 137 (`backHref`, *Back to the list* or *Back*) and the To do return of #744 (`fromToDo`, `toDoAt`, *Back to To do*).
  Only the markup changed (`a.back-link` instead of `p > a`); the `from` and `at` hidden fields of every form stay.
- The summary holds, in order: the `h1` (counterparty, or *no counterparty*), the *name completed* line, the description (no paragraph when there is
  none), the amount (same text and classes), the category line, and one muted meta line with booking date, account link and status words. The date
  stays visible, so no figure loses its age (hard rule 9). A bookkeeping row's `transferError` is at the end of the summary card.
- The category line is read-only and mirrors the list's category cell (same message keys, `transactions.noCategory.tag` for the warning tag): transfer words (with *by hand* and *crosses scope*), the
  *Split* tag linking to `#split` (with *check split*), or the category tag with its dot, how it was chosen and *archived*. *No category* is the
  one warning tag (`tag warn`); a *no category by choice* row (`handNone`) is a plain tag, because the owner decided it. `section#category` below
  keeps all its forms; its *No category* stays muted text so the page warns once.
- Buttons: `class="secondary"` became `outlined`; `destructive` stays; each card has at most one filled button.
- The date, account and status moved out of `dl.fields` into the meta line (the dot between them is a CSS `::before`, not text in the template).
  The technical `dl.fields`, the delivered fields and the raw text stay in the fold, now inside a card.
- The note section got the id `transaction-note` (the textarea already uses `note`).
- No controller, view model, route, form field or message text changed. No existing assertion changed.

## Left out
The list's sign format for the amount (#802) and a fold for the lower sections (#803).

## Checked
A row the owner marked *Not a transfer* shows its category in the summary (the summary branches on `transaction.transferred`, not `hasTransfer()`;
the detail view also builds a transfer view for that answer), and a test pins it. The cloud session that built this had no JDK 25 and no access to the dependencies, so CI is the compiler and the first run of the tests
(`AGENTS.md`, *Build and test*). The page was not looked at in a browser there.
