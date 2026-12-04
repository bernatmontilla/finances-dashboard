# 420: the inbox's older-rows count leaves out transfers

Issue #420, a follow-up of #311.

## Decisions

- `TransactionService.OLDER_UNCATEGORISED_WHERE` now holds `t.is_transfer = 0` itself (the one test every sum uses, decision 96). The
  clean-up page (`CategoryService.OLDER_ROWS`) and `olderUncategorisedCount()` read that one constant, so the inbox line "N older rows are not
  categorised" equals the number of rows the clean-up lists (groups and the rows without a counterparty).
- This ends decision 309's wording that the older count is "the inbox's own definition but for the date". The inbox itself still lists a
  transfer row (a booked, uncategorised transfer on or after the start date stays in it, as before), so the older count and the inbox now differ
  in transfers on purpose. `REVIEW_INBOX_WHERE` and `INBOX_LISTED_WHERE` are unchanged.
- Nothing is cached; the start date is still read inside the statement.
- Marking an older row *Not a transfer* sets `is_transfer = 0`, so it is counted (and listed) again.

## Not decided here

Whether the inbox should stop listing transfers (it lists them on purpose; a category on one is refused) is a separate question.
