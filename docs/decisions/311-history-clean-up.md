# 311: history clean-up

Issue #311 (M6). The rows booked before the inbox start date (#309) stay uncategorised. The page `/history-cleanup` lets the owner clean them up
in a few choices, because a few counterparties cover most of history. Using it is optional (PRODUCT.md, *Categorisation*).

## Decisions

- **Which rows.** `TransactionService.OLDER_UNCATEGORISED_WHERE` (`REVIEW_INBOX_WHERE` and `booking_date < start`, the start read inside the query)
  and `is_transfer = 0` (a transfer has no category, #96), grouped only when the shown counterparty is not empty. `olderUncategorisedCount()` (the
  inbox line) uses the same constant. It does not exclude transfers, so its number can be a little higher than what the page lists; not changed here
  (follow-up #420). Rows without a counterparty cannot be grouped: one muted line with their count links to the transactions filter.
- **Group key.** The account scope and `lower(trim(shown counterparty))`, computed in SQL (`CategoryService.OLDER_KEY`). The page posts that key
  back and the writes use the same expression, so what is shown is what is written. SQLite's `lower` folds ASCII only; the worst case is that two
  spellings show as two groups, which is harmless (the owner sets both). `RuleMatcher.fold` cannot be used: it cannot group in one paged query.
- **One paged query.** `olderGroups(sort, page)`: one `group by` with count, signed sum, sum of absolute amounts, first and last date and the newest
  row id; 50 groups a page (`PAGE_SIZE`), fully ordered (count desc, abs-sum desc, key, scope; or abs-sum first) so paging is stable. The shown name
  is the newest row's counterparty from one `in (...)` read. The test builds 20,000 rows over 500 counterparties and asks for page 0 in under a second.
- **Sums.** Signed integer cents, `Money.eur(...).format()`. *Total amount* sorts by the sum of absolute amounts (how much money the group covers) and
  shows the signed sum.
- **Setting a category.** `setHandForOlderGroup(scope, key, category)` checks the category like `setHand` (unknown, archived, wrong scope; a blank
  key is 404), then one `insert ... select` of the group's rows that are still in `OLDER_UNCATEGORISED_WHERE`. A row with a hand category, a split,
  a rule category, a "no category" mark or a skip mark, a transfer, and a row on or after the start date are not in that `where`, so they are never
  touched (hard rule 10). It adds no rule; the log line holds a count only (rule 11). A row that arrives between viewing and posting and falls into
  the group is categorised with it: the owner chose "all old rows of this counterparty".
- **Rule offer.** After a set the page redirects with `offer=<newest id>`. The fragment `ruleOffer` now takes the form action (`/review/rule` or
  `/history-cleanup/rule?sort=...`); the clean-up has its own `POST /history-cleanup/rule`, which does what the inbox does and redirects back with
  the count. `rememberRule` uses `REVIEW_INBOX_WHERE`, so it catches old and new rows alike.
- **Leave these uncategorised.** One `insert ... select` of skip marks (the inbox's own *Leave uncategorised*, already exported and restored,
  decision 214) for the group's rows. They drop off the list and out of the inbox line; each row can be undone on its transaction page.
- **Progress.** One query over the old rows (booked, still reported, not a transfer, before the start date): total, those with a category (hand,
  split or rule category not under a "no category" mark), and those left (skip or "no category" mark, without a category). "X of Y old rows
  categorised" always shows when Y > 0, "Z left uncategorised" when Z > 0.
- **Layout.** A card per group on a phone (name and scope, signed sum, rows and date range, the suggestion as a button, a labelled category select
  with its button, *Leave these uncategorised*); on a wide screen the same card becomes one grid row. No script, every control at least 44 px, the
  sort is two links (`aria-current`). Not a table: the card has forms in it, and one structure keeps the phone and the laptop in step.
- **Menu.** A Settings page (`nav('settings')`) with a hub entry in `settings.html` after *Category rules*. The entry inside an expanded Settings
  menu belongs to #353.
- **Changed assertions (hard rule 3).** `ReviewPagesTest` asserted that the inbox's older-rows line links to the transactions filter; the spec
  changes it to `/history-cleanup`. `LayoutPagesTest` lists the new page among the Settings pages and the hub links.

## What this covers of #260, #261 and #263

- #260 (several counterparties at once): partly. Old rows only, one group per step.
- #261 (leave several rows uncategorised): covered for old rows, by group; not in the inbox.
- #263 (a count per counterparty on the inbox rows): not covered.

## Left out (filed)

Several groups at once and ticking rows inside a group (#418), undo for a whole group (#419), the inbox line excluding transfers (#420).
