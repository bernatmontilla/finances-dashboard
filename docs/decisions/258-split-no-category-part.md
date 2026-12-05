# 258: a "no category" part inside a split

Issue #258 (M7, bundle #578). One part of a split can be "No category" by hand. It is the owner's spending, it has no category, and no rule changes it.

## Decisions

- **Storage: a table of its own, `split_no_category_part` (V45)**, the pattern of `split_advance` (#156). `transaction_split_part.category_id` is `not null` and
  every reader joins `category`, so putting these parts there would have changed what each reader means. Columns: `id`, `transaction_id` (references
  `transaction_split`), `position` (> 0, this kind of part's own count from 1), `amount_cents` (never 0, either sign), `note` (1 to 200 characters),
  unique `(transaction_id, position)`. SQL only; it changes no existing row. Only `CategoryService` writes it: `setSplit` updates by position (a part keeps
  its id while its position stays), `removeSplit` clears it first. An older backup restores with it empty (the backup is `VACUUM INTO`; no backup code
  changed).
- **The form value is `none`**, the value #144 already uses for a whole transaction (`SplitParts.NO_CATEGORY`). Each row's category `<select>` has the
  option after the empty one. `none` together with a name is `SPLIT_PART_BOTH` (the same refusal as a category with a name). A split has 2 to 10 parts in
  all, of any kinds, and a split of only no-category parts is allowed. Any scope, either sign, because nothing about a part without a category depends on
  the scope; the transfer refusal of `setSplit` still holds. `SplitParts.Part` gained a `noCategory` flag (exactly one of category, person, no category);
  a four-argument constructor stays for the others.
- **What counts.** `SpendingService.spending` has a third `union all` branch over the new table with `null as category_id`, so budgets, the reviews and the
  forecast, which read it, follow. The "No category" filter of `TransactionService.where` matches a split row that has such a part, and `totals` adds
  only those parts for that filter, so the monthly review's "No category" line and its link agree. Every other reader of splits keys off the existence of
  `transaction_split` (rule columns, inbox, income, review marks, mismatch count) and is right without a change: a split with only no-category parts is a
  split (not in the inbox, not income, its hand choice hidden).
- **Display.** `Split` gets a third list, `noCategory`; `splits(ids)` reads it in a fourth query. The transaction page lists the parts as "No category"
  linking to the filter. The split form shows them selected, after the category parts and before the advanced ones, as saved.
- **Export (hard rule 4, both contracts stay at version 1).** A new zip entry at the end, `split_no_category_parts.csv` (`id`, `transaction_id`, `position`,
  `amount`, `amount_cents`, `currency`, `note`); a last column `no_category_parts` in the transactions file, the amounts of the parts joined by `; `
  (a list of numbers, written as they are, not guarded). `split_parts` and `split_parts.csv` still list category parts only.
- **Logging:** the existing count line only; no amount, note or counterparty.

- **The migration is V45, not V40**: #439, #567, #575 and #583 merged `V40` to `V42` while this was built, and #564 and #539 are before it in the merge order (V43, V44), so this one took
  the next free number (`MigrationV45Test`; main's earlier migration tests are untouched).

## Changed assertions (hard rule 3)

The spec adds an entry and a column to two public formats, so the tests that list them changed with it: `DataExportTest` (39 entries, and the tests that
count entries from the end moved by one), `SettingsBackupPagesTest`, `NotificationSettingsPagesTest`, `TransactionExportTest` (the header ends with
`no_category_parts`). Nothing was loosened or deleted.

## Left out

Rules that give a part a category; a part without a category on the review inbox's own pages.
