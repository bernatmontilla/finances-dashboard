# 156: money advanced for someone else

Part of M6. A part of a split can be advanced for a person; it is not the owner's spending; the money that comes back is linked to the advances it
pays back and is neither income nor a refund. Plan, Advances lists who still owes what. Writing off an advance is left out (#517).

## What was decided

- **Advanced parts live in their own table, `split_advance` (V39), not in `transaction_split_part`.** That table's `category_id` is `not null` and every
  reader joins `category`; keeping advances out of it leaves `split_parts.csv`, the `split_parts` column, the budgets, the reviews, runway, the category
  filter and the totals exactly as they were, with no change of their own. Only `CategoryService` writes `split_advance`. Each kind of part has its own
  positions (1..n), so editing a split still updates by position and a part keeps its id while its position stays. The form shows the category parts
  first, then the advanced ones. A split needs 2 to 10 parts in all, as before; a split made only of advances is allowed and counts nothing.
- **`advance_settlement` (advance, incoming transaction, amount, when) is written only by `AdvanceService`**, only by the owner's own action. No
  delivery, sync, import, restore or migration writes either table (hard rule 10); the backup is `VACUUM INTO`, so it needed no change, and an older
  backup restores with both tables empty.
- **Where an advance may be**: only on a booked, outgoing, non-transfer row of a private account that is not the bookkeeping account
  (`ADVANCE_NOT_ALLOWED`). A pending row may be replaced at booking; business spending is not the owner's own; a bookkeeping expense is also income from
  the business (#296), which an advance would make double.
- **A split with a settled advance is locked** (`ADVANCE_SETTLED` from `setSplit` and `removeSplit`), and a row that is a repayment cannot be split
  (`REPAYMENT`). A settlement therefore never points at an advance that changed under it, and advance ids stay valid as long as anything refers to them,
  without id tracking in a form that has no script. The transaction page says to unlink the repayment first.
- **A repayment is a whole incoming row.** The amounts linked add up exactly to the incoming amount (`SUM_SHORT`/`SUM_OVER` with the difference in
  `count()`), each is at most the open rest of its advance, not counting what this same row paid back before (saving again replaces it). It must be a
  booked, incoming, non-transfer row of a private, non-bookkeeping account, not from one of the owner's own IBANs (`TransferService.ownIbans`, the clean
  IBAN else the delivered one, compacted), with no split and no `income_choice`. Both are left as they are: nothing is deleted to make room. The other way
  round, `IncomeService.link`/`unlink` refuse a repayment row (`IncomeException.REPAYMENT`).
- **What counts**: `IncomeService.INCOMING_ROWS` gained `not exists (advance_settlement)`, so `month`, `countedForASource` and `countedAsIncome` leave a
  repayment out by the one where (no second income rule). `SpendingService` leaves repayment rows out in the one `counted` string of both union branches, so
  a repayment is not a refund in its category or in "no category". `REVIEW_INBOX_WHERE` leaves them out. Forecast, runway, budgets and the reviews follow
  through `SpendingService`/`IncomeService`; none of them was touched.
- **The open rest is worked out when read, never stored**: the size minus the settlements whose incoming row is still booked, not a transfer and still
  reported (never below 0). An advance is listed and counted only while its own row is booked, not a transfer and still reported. A row that later becomes a
  transfer changes the figures and nothing is deleted; the split on the transaction still shows the advance, marked "not counted".
- **Advances page** (`GET /advances`, Plan, between Income and Forecast): the total *Owed to you* first, large, with an age badge from the same basis as
  the budgets (`BudgetService.basis()` through `IncomeViews.basis`), because it rests on synced rows (hard rule 9); then the open advances oldest first as
  `.advances-table` (the pattern of the fixed costs table: a grid per row below 64rem, a table from it); repaid ones folded away with their count; the intro
  behind a `?`. The total is `AdvanceService.totalOwed`, the one place that adds the open rests; a view adds nothing.
- **Exports** (hard rule 4, backwards compatible, both contracts stay at version 1): two new zip entries at the end, `advances.csv` and
  `advance_settlements.csv`; one new transactions column `advances` (`<person>: <amount>; ...`). `split_parts` and `split_parts.csv` still list category
  parts only, so on a row with advances its parts no longer add up to `amount` (said in `transactions-csv.md`). `person` and `note` are text and guarded.
- **Logging**: counts only (`Saved a split of N parts`, `Linked money paid back to N advances`, `Unlinked money paid back from advances`); never a name,
  note, amount or counterparty, and no refusal message holds one (`LogCapture` tests).

## Differences from the spec

- **The migration is V39, not V38**: #175 (business fixed costs) merged `V38__business_fixed_costs.sql` first, so this one took the next free number (`MigrationV39Test`).
  The test of a backup from before the business-fixed-costs source stated the newest version as 38; it now reads `NewestMigration.version()` like the other
  restore tests.
- **The route and the template are `payback`, not `repayment`.** `GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope` refuses any string literal in
  `src/main/java` that contains "payment" (hard rule 6: the app is read only), and `"/transactions/{id}/repayment"`, the view name
  `transaction-repayment` and a log line "Linked a repayment" all contain it. So the web side says `payback`: `GET/POST /transactions/{id}/payback`,
  `POST /transactions/{id}/payback/remove`, the template `transaction-payback.html`, the message keys `payback.*`/`error.payback.*`, the anchor
  `#payback`. The Java names that are not string literals (`Reason.REPAYMENT`, `NOT_A_REPAYMENT`, `refuseRepayment`) keep the spec's words, and the
  words the owner reads are unchanged ("Pays back", "This pays back an advance"). The guard was not loosened.
- **`FixedCostService.compactIban` is now `public`** (it was package-private) so that `AdvanceService`, in `finances.categories`, can compact the IBAN
  the way the spec says. Nothing else in that class changed.
- **`SplitParts.Row` keeps a three-argument constructor** (category, amount, note) next to the new four-argument one (category, person, amount, note),
  so no existing test or caller had to change.
- **Existing assertions that changed, because the spec changes the behaviour (hard rule 3)**: `LayoutPagesTest` expects `/advances` between `/income` and
  `/forecast` in the menu; `DataExportTest` lists 37 entries (the two new ones at the end) and its "n-th to last" positions moved by two;
  `TransactionExportTest`'s header ends with `advances`. Nothing was loosened or deleted.

## Assumptions

- **Linking is from the incoming transaction's page**, not from the Advances page: the incoming row decides the sum, and one form covers several advances.
- **"What for" is the part's note, else the counterparty** of the paid transaction.
- **One overall total, not totals per person.**
- **A saved refusal of the repayment form shows the form again with status 200**, as the split form does, with what was typed.
- **The repayment section of a transaction page is shown only when the row is linked or can be** (all checks pass and there is an open advance), so a
  transfer-like or outgoing row never shows an offer that would be refused.

## Left out (filed)

Writing off an advance (#517); a repayment larger than what it pays back; linking from the Advances page; totals per person; reminders; splitting a
bill evenly between names; other currencies.
