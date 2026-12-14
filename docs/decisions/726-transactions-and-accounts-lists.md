# 726: the transactions list and the accounts list read as lists

First slice of #726 (M11). Picture: `docs/product/design/transactions.html`; patterns: *A list page* and
*Table* in `docs/product/DESIGN.md`. Where things are and how they look change; no figure, domain rule
or existing URL does. The account page in parts and the transaction page are left out (#755, #756).

## What was decided

- **Filter card**: search, a *Month* select and an *Account* select shown; everything else under *More
  filters* (a `details`, closed unless a field behind it is set: scope, dates that are not one listed
  whole month, direction, category, income, hint, min, max, or two or more accounts). One filled *Show*
  button and *Clear filters*. The field names and the class `filter-form` stay, so the script of #373
  (submit on change) works unchanged.
- **Month is a redirect, not a parameter of the list**: `GET /transactions?month=YYYY-MM` answers 302 to
  the same list with `from`/`to` set to that month's first and last day (page reset, every other
  parameter kept through `TransactionViews.href`); `month=any` clears them; an empty `month` leaves them.
  The list's own address, the `?back=` link (#137), the export and bookmarks therefore never see `month`.
  A malformed `month` shows `transactions.filter.error.month`, no list, no totals.
- **The select shows what the dates are**: a whole month of the 24 listed (the current one and 23
  before) selects it; no dates select *Any time*; anything else selects *Dates under More filters*. The
  option the filter already has posts an empty month (`MonthOption.posted()`), any other option posts its
  month, so a date typed under *More filters* is never undone by a select that still shows the old month,
  and choosing a month always wins.
- **Account select and the boxes are one parameter**: the select posts `account=<id>` (or empty), the
  boxes of #136 keep `name="account"`, so the filter is their union. `FilterForm` drops empty parts of
  the list (`,1,2` is `1,2`). With zero or one account the select shows it and no box is ticked; with two
  or more it says *Several accounts*, the boxes are ticked and *More filters* is open.
- **How old the list is** (hard rule 9): the oldest last delivery among the accounts the filter covers
  (the named accounts, archived ones too; else those of the scope; else every active one), only accounts
  that have delivered, shown through `fragments :: delivered`; *No transactions delivered yet* when none
  has. The rule of fixed costs (decision 63): a list is only as current as its least current account.
  `TransactionViews.oldestDelivery` is pure. The count line is a `div`, not a `p`: the age badge is a
  `details`, which closes a paragraph. The private-expenses source line had the same fault and is a
  `div` too.
- **The table** is `table transactions-table` with the `.table` part of #722: date, counterparty with
  its description and note on one muted line under it, amount, category as a tag, account (not on the
  account page). Description and counterparty sorts share the counterparty head. Below 43.75rem a row is
  a block: counterparty and amount; the description with ` · date · account` after it (phone-only span,
  the date and account cells are hidden); the tags. At 360 px a row with a category is three lines.
- **Table layout is fixed from 700 px**: date, amount and (on the list) pick are rem widths, category and
  account are shares, the counterparty takes the rest and cuts its text to one line. With the automatic
  layout a long name or tag pushed the table past the screen between 700 and 1140 px (the `ui-checker`
  swept 360 to 1920 px). Re-sweep that range when the columns change.
- **Known and left**: the union of the account select and the boxes cannot narrow (choosing account 3
  while 1 and 2 are ticked gives 1,2,3; untick the boxes first); the *Add a balance* link leads to a
  closed `#balance-new` fold, to be settled with the account page in parts (#755); the list's age line has
  no stale mark of a failed bank link (the accounts list has).
- **No fold in a row**: the *as delivered* fold and the long-text folds (#109, #221) are gone; long text
  is cut to one line by CSS (`text-overflow`), the whole text is in the element's `title`, and the
  transaction page holds the description, the note and the delivered fields in full. `GuardTest` allowed a
  cut-off only behind a `details.clip` opener; it now also allows `.transactions-table`, whose cut
  elements carry the title (`TransactionsPagesTest.theTableHasNoFoldInARowAndTheTitlesCarryTheWholeText`).
- **Date and amount** are `Row.shortDate` (`DateText.shortDate`, `12 Dec`, with the year when it is not
  this year, in a `<time datetime title>`) and `Row.signedAmount` (`AmountText.signed`, `− €43.21`,
  `+ €12.50`). The totals line keeps its own formatting. Aria labels keep `Row.date` and `Row.amount`.
- **Category** is a `.tag` (the name with its colour dot, a link to `?category=`), a `.tag.warn` with the
  sign for *no category*, the transfer words and the *Split* link; the how-key and the state words
  (pending, no longer reported, split check, archived, possible transfer, by hand, crosses scope, name
  completed) follow it. Pending and no longer reported moved here from the date cell.
- **CSV download** is the same POST form with the same hidden fields, a quiet button below the table (it
  cannot sit inside the pager row: in *choose several* mode the pager is inside another form).
- **The deliveries list** (*Last delivery per account*) is a fold below the table.
- **Accounts list**: unchanged row pattern (`RowLayoutPagesTest` guards it); an out-of-date balance of
  an active account gets one link: manual `#balance-new`, CSV `/accounts/{id}/import`, bank
  `#account-bank`, the private-expenses account `/settings#private-expenses` (`AccountViews.updateLink`);
  archived rows get none. The kind word left `row-detail` (the kind heading says it). The anchors
  must survive the account page follow-up (#755).

## Tests that changed because this changes what a page shows (hard rule 3)

- `TransactionsPagesTest`, `RowLayoutPagesTest`, `ImportPagesTest`, `PrivateExpensesPagesTest`: a row's
  amount is `− €12.34` / `+ €1,234.56`; one submit button in the filter form (was two); five table columns
  on the list and four on the account page (were six and five); no `<details>` in a row, so the three tests
  of the *as delivered* and long text folds now check the title and the transaction page; *no category* is
  `⚠ no category`; the search test no longer asserts `open="open"` (the dates are a whole listed month, so
  *More filters* stays closed, which depends on today: `theCardShowsSearchMonth…` and `TransactionViewsTest`
  pin it with relative dates); the stylesheet test names the new rules and no longer expects the 64rem
  always-open filter panel, which the design replaces by *More filters* at every width.
- `TransactionViewsTest`: `FilterForm.hasMore()` is replaced by `TransactionViews.card(...).open()`.
- `GuardTest.textIsOnlyCutOffByTheCssOfAnOpener`: see above.
- Two test methods of `RowLayoutPagesTest` keep their old names although their column counts changed: JUnit
  orders a class's methods by a hash of the names, and `aProposalAndARejectionHaveTheSameShapeAndKeepTheirActions`
  only passes when it runs before the test that enters an "Example Telecom" fixed cost. That order
  dependence is older than this change.
