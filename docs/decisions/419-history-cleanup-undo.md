# 419: undo for a whole history clean-up write

Issue #419 (M7, bundle #578). The owner chose *A, right after the write only* (comment on the issue): no table, no migration, no export change.

## Decisions

- **A write is found by its time.** Every row of one group write (*set a category*, *leave uncategorised*; the several-groups write of #418 and the
  ticked-rows write are each one write too) stores the same `set_at`. `undoOlderSet(at, category)` deletes the `transaction_category` rows with that
  `set_at` and that category; `undoOlderLeave(at)` deletes the `transaction_review_skip` rows with that `set_at`. Each runs in one transaction and
  returns how many it removed.
- **Rows the owner changed since are left alone** (hard rule 10). Another category, or the same one set again on the row's page, stores a new
  `set_at`, so it no longer matches. A row that became a transfer, got a split, was marked "no category" or became the repayment of an advance is
  excluded by the statement itself (`UNDO_UNCHANGED`), and a row that got a hand category since is not given back to the *leave* list.
- **The time is chosen by the page, not read back.** The write methods got an overload with `Instant at` (the old ones delegate with the clock);
  `CategoryService.writeTime()` gives the controller the instant. It goes in the redirect as `at=` (and `cat=` for a set), next to `set=`/`left=`.
  The notice shows **Undo** only when a write changed rows (`set` or `left` above 0) and `at` parses; otherwise nothing is offered.
- **`POST /history-cleanup/undo`** (`kind` = `set` or `left`, `at`, `category` for a set, `of` = how many the write changed, `sort`, `page`) redirects with
  `undone=N&of=M#undone`; the page says "Undid N of M rows". A kind, time, count or category that cannot be read is a 400. A plain form post, no script.
- **Only right after.** Nothing is stored, so a later visit to the page (without the parameters of the redirect) offers no undo. The same write
  can be undone twice; the second removes 0 and says so.
- **A time collision.** Two writes in the same instant with the same category are indistinguishable. The clock has sub-millisecond precision and the writes
  follow a click each, so this is not worked around.

## Changed assertions (hard rule 3)

The spec carries `at` and the category in the redirect, so two assertions of `HistoryCleanupPagesTest` that compared the whole `Location` of the
several-groups and ticked-rows writes (`...&set=3#set`) now check the start and the `#set` end, with `&at=` after `set`.
