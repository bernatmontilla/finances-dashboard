# 99: splitting a transaction over several categories

## What was decided

- **Two tables of their own, written only by `CategoryService`** (V17, decisions 81 and 88): `transaction_split` (one row per split: the
  transaction, the amount it was made for, when it was saved) and `transaction_split_part` (id, position, signed amount, category, optional
  note of at most 200 characters). No delivery, import, sync, restore or migration writes them; a restore of the same data replaces the whole
  database, so the splits come back with it (the backup is a `VACUUM INTO` of the file, so it needed no change). The migration only creates
  tables. A part has an id of its own so that M6 can refer to it. Editing a split updates parts by position, so a part keeps its id while its
  position stays; extra rows are deleted, new ones inserted.
- **A split decides the category of its row; what was there stays.** The hand choice (`transaction_category`) and the rule columns are not touched
  when a split is saved, so removing the split brings back exactly the category it had (hard rule 10). `Assignment.How.SPLIT` has no category id,
  so `has()` is false; its only caller is `CategoryViews.label`, which shows a split before anything else. Rule passes keep filling the rule
  columns of split rows (`categoriseNew`), but *Apply the rules*, its preview and a remembered rule's catch skip them, as they skip a hand choice;
  a rule never creates, changes or removes a split. Setting the category by hand on a split row is not offered (the form is hidden while a split
  exists); a direct post would store a hand choice that the split hides.
- **The review flag is worked out when read**: a split needs review when `transactions.amount_cents <> transaction_split.amount_cents`
  (`Split.needsReview()`, `Assignment.splitNeedsReview`). A sync writes nothing to a split and nothing is adjusted: the parts still count as
  entered. Saving the split again records the current amount and clears the flag; removing it clears it too.
- **Parts** (`SplitParts`, pure, integer cents through `Money.parse`): 2 to 10 parts, sizes typed without a sign (a `-` is refused, so is `+`),
  the sign is the transaction's; a row with neither category nor amount is ignored; the last used row may leave its amount empty and takes the
  remainder; with every amount typed the sum must equal the size exactly (the refusal carries the difference in `CategoryException.count()`, never in
  the message); a part of 0 and a remainder of 0 or below are refused, each with its own reason; a 0.00 transaction cannot be split. The same
  category may appear twice.
- **Categories are checked as for a hand choice** (exists, active, fits the account's scope) with one exception: a category that is archived but
  already in this transaction's split may stay when the split is edited, so editing a split does not force a change nobody meant. Archiving a
  category that parts use is allowed; the part keeps showing it, marked archived.
- **Filter and totals** stay in the one `TransactionService.where`/`totals`, every value bound. A split row matches a category filter when any part
  has that category (once, however many parts); "No category" never matches a split row. With a category filter the incoming and outgoing totals add,
  for a split row, only the parts of that category; every other row adds its amount, as before; without a category filter nothing changes. The
  `abs(amount)` and direction filters still read the whole transaction. The category-plus-date query still runs on `transactions_by_date`
  without a temporary sort (`TransactionSearchTest`).
- **Kept, not deleted**: in `deliverFromBank` a pending row with a split is kept and marked as no longer reported, like one with a note or a hand
  choice. `deliver`/`storeOne` are untouched.
- **Review inbox**: `REVIEW_INBOX_WHERE` leaves split rows out (page, overview count and a remembered rule's catch). `skip` is refused for a split
  row (`NOT_SKIPPABLE`), as it is for a row with a category.
- **Categories page**: `usage` counts parts (`Usage.bySplit`); a category used by a part is in use and cannot be deleted; merge moves the parts in
  the same short transaction. The existing usage line is unchanged; a second line appears only when parts exist.
- **The form needs no script.** `GET /transactions/{id}/split` shows `max(3, parts + 1)` rows (at most 10, at least what `rows` asks). *More parts*
  is a second submit button with `formmethod="get"` (a GET that adds one row), not a plain link: a link cannot carry what was typed, a form GET
  does. A refused save shows the form again with what was typed and, for a sum that is off, the difference. Rows are stacked at 360 px, controls at
  least 2.75 rem.
- **Logging**: counts only (`Saved a split of N parts`, `Removed a split`); never an amount, note, category name or counterparty (hard rule 11);
  a refusal's message names its reason and field only.
- The spec names `transactions.html` and `account.html` for the list rows; both include the one fragment `fragments.html :: transactions`, so the
  row is changed there.

## Left alone

`TransactionService.deliver`/`storeOne`, `CsvImportService`, `BankSyncService`, the backup format, `.github/`.

## Merging with other open work

The migration number and the shared code may need a rebase for whichever of #153 (#96, transfers) and this PR merges second: #153 adds a
`V16__transfers.sql` that already collides with main's `V16__review_inbox.sql` and will be renumbered, and it touches `TransactionService.where`
and `totals` and `CategoryService`, as this PR does. If #153 merges first and takes V17, this migration becomes the next free number; the two
tests that state the database version (`SettingsBackupPagesTest`, `BackupServiceTest`) follow the highest number.
