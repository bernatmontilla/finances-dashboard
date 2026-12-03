# 310: category suggestions in the review inbox

**Status:** done. **Issue:** #310. First slice; the keyboard shortcuts are #403.

## What it does

Each review-inbox row gets a suggestion: the category the newest categorised row of the same counterparty
has. A button (colour dot and name) posts it to the existing `POST /review/{id}/category`, so accepting is the
same hand choice and the same rule offer as choosing from the list. *Accept all suggestions on this page* opens
a confirm page of its own (it works without script) and stores a hand choice for each row on it, without a rule.

## Decisions

- **Same counterparty** is what #147 means: an equal, non-empty `RuleMatcher.fold` of the shown (clean)
  counterparty, on an account of the same scope. The IBAN does not count. A row without a counterparty and a
  transfer get no suggestion.
- **History** is every booked row still reported, not a transfer, of any booking date (also from before the
  inbox start date). The inbox rows themselves have no category, so they are never history. Since #423 the history is bounded to a
  two-year window (`docs/decisions/423-suggestion-scan.md`).
- **A row's category** is read in the order the rest of the app reads it: the largest part of a split (ties:
  lowest position), else the hand choice, else the rule's category; a row marked "no category" (#144) or without
  any of these is passed over.
- **"Most recent"** is the newest booking date, then the highest id. Not when the category was set: a rule's
  result has no timestamp, and a booking date survives a restore.
- **Archived or wrong-scope categories** are passed over and the search goes on further back (the suggestion
  stays useful after an archive). A split whose largest part is archived is passed over whole.
- **"(also: X)"** is the category of the next usable row when it differs. Text only, no button.
- **Reading** is one call per inbox page (`CategoryService.suggestions`), in batches of `batchSize`, newest first
  with a keyset, outside any write transaction, and it stops when every counterparty of the page has two usable
  rows. Nothing is stored or cached; the picking itself is the pure `Suggestions.pick`.
- **Accept all** posts `pick=<id>:<category>` for what was shown, so no figure is worked out again.
  `CategoryService.acceptSuggestions` checks everything first (no pick, more than a page, unknown row, transfer,
  unknown, archived or wrong-scope category) and one refusal stores nothing; each insert is guarded by
  `INBOX_LISTED_WHERE`, so a row that left the inbox in the meantime keeps its own choice and is not counted.
  No rule is made or offered (fifty offers would defeat the point), the same as #147. The log holds a count only.
- **No new write path** for a single accept, no migration, no property, no new dependency.

## Left out

Keyboard shortcuts and the inbox *?* help: #403.

## Demo

The oldest private insurance premium of the demo set has its category by hand, so the newer ones in the inbox
show a suggestion.
