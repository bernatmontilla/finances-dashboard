# #590 Show and filter on the category_hint of a private expense

Part of the M8 bundle #639. Left out of #171 (`171-rule-category-hint.md`), which keeps the hint in the stored `raw` and reads it with
`TransactionService.HINT_NOW`.

## Decisions

- **One reader.** The page of a transaction, the filter and the category rules all read the hint through `HINT_NOW`; nothing new is stored, no
  migration. `TransactionService.categoryHint(id)` gives the hint of one row, empty for a row of another source, an expense without a hint and a
  blank one.
- **Shown on the transaction page**, in the folded details next to the source and the reference (it says where a category came from, not what the
  owner should do), with a link *Show the transactions with this hint* to `/transactions?hint=…`. It is text from the tool, escaped like every
  other delivered text. It is not in the transactions CSV: the contract is unchanged (hard rule 4) and the hint is the tool's, not the owner's.
- **Filter `hint`** (`TransactionFilter.hint`, `FilterForm.hint`): one text box in the other filters, shown only when the private-expenses source is
  configured or a hint is already in the address. The whole hint must match, ignoring the case of ASCII letters (SQL `lower(trim())` on the stored hint and `lower()` on the typed one, so
  what is copied from the transaction page always matches); it is not a *contains*, like the rule condition (#171): "food" must not list "pet
  food". A row without a hint, and every row of another source, never matches. The value is bound; a blank value does not narrow.
- **It belongs to `TransactionService.where`** like every filter, so the list, the totals, the export and a link that keeps the filters
  (`TransactionViews.href`, `?back=`) agree; the filter form, the export form and the choose-several form carry it, and the summary names it
  (*hint …*).
- Not a choice list: listing the distinct hints would read the `raw` of every expense on every page.

## Assertions

No existing assertion was changed.
