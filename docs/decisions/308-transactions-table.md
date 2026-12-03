# #308 The transactions page as a table, the transaction page in a new order

Part of M6 *simple and clear*. Markup and CSS, one view method; no route, form field, calculation or migration changes.

## Decisions

- **One copy of each row.** `fragments :: transactionsTable` renders one `<table class="transactions-table">`. Below 64rem the CSS turns every `<tr>`
  into a small grid (counterparty and amount, then date and account, description, category), from 64rem it is a real table. There is no second,
  hidden list: two copies would double the links for a keyboard and break the "once" assertions. Because `display: grid` makes some browsers drop the
  table semantics, the elements carry the explicit `role`s of a table.
- **The account page keeps `fragments :: transactions`** (the `<ul class="list transactions">`). Making it the same table is #396.
- **The filter panel** stays one `<details class="filters">` with every field's `name` and `id`; the fields sit in `.filter-fields`, a grid above the
  table (above, not beside it, so the six columns keep their width next to the sidebar). From 64rem, only where `::details-content` is supported
  (`@supports selector(::details-content)`), the panel is shown open and its summary hidden. Everywhere else it is the folded `<details>` of before:
  the summary is never hidden outside that block, so no browser is left without a way to the filters.
- **Summary bar** is the existing `section.totals` restyled from 64rem (one wrapping line); no new calculation.
- **The category dot** is `<span class="dot cat-N" aria-hidden="true">` with `background: var(--cat)`; `N` comes from `CategoryViews.Label.colourClass()` (the
  one rule of `CategoryColour`). The name is always beside it, so colour is never alone. A row without a category, a split and a transfer have no dot.
- **Incoming money** keeps the #78 rule: no plus sign, the green figure, and a 3px left rule on the row (a shape, not only a colour).
- **The transaction page** order: counterparty, amount, booking date / account / status (the booking date and the status stay visible, hard rule 9),
  description, category, note, transfer, split, links; then *Details* (`fragments :: fold`) with value date, source, reference, first and last seen,
  what the bank delivered and the raw text. Every form, action, anchor id and message key is unchanged.
- Reading order: the date cell is the first cell of a row (column order), so on a phone the counterparty is first on the screen but second in the
  source order. A screen reader reads the row in column order, as a table is read. The same holds for the keyboard: the account link is tabbed after the category
  links although a phone shows it above them. Accepted: the column order is the spec's, and a second copy of the row would be worse.
- On a phone the date track is `fit-content(50%)`, so a long mark (*removed in the bookkeeping tool*) wraps instead of widening the row past 360 px.

## Assertions changed (hard rule 3, the spec changes the markup of `/transactions`)

- `RowLayoutPagesTest.aTransactionRowStartsWithTheCounterpartyAndKeepsTheAmountInItsOwnCell`: only `/accounts/{id}` stays in the loop; the table has its own
  test in the same class.
- `PrivateExpensesPagesTest`: `<li class="…removed"` became `<tr … class="…removed"`.
- `TransactionsPagesTest`: `doesNotContain("class=\"list transactions\"")` became `doesNotContain("transactions-table")`.

## Left out

The account page as a table (#396), sorting by a column (#397), the review inbox in the new style (#398).
