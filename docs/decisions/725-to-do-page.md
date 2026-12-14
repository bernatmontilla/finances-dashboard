# 725: To do, one page for what needs the owner (M11)

`/review` is *To do*: four tabs (*Categorise*, *Transfers*, *Fixed costs*, *Income*), each with its count, and
*Categorise* shows one transaction at a time on a card. The list of before stays one link away, as a table.

- **No URL changes.** `/review` stays the address of the menu entry, the weekly digest and the overview. The
  tabs are `/review`, `/review/transfers`, `/review/fixed-costs`, `/review/income`. The three last ones only say
  how many things wait and lead to the page that answers them (`/transfers/proposals`, `/fixed-costs`,
  `/income#proposals`): how proposals are found is not touched.
- **Which view `GET /review` shows.** `view=one|list` in the address wins and is remembered; else any parameter of the
  list's own links and redirects (`page`, `offer`, `caught`, `set`, `left`) means the list, so every old address and
  every redirect of a list post still lands where it did; else the remembered view; with none, the card.
- **The view is a cookie**, `review-view` = `one` or `list`, `Path=/review`, `HttpOnly`, `SameSite=Strict`, one year. It
  holds no data and nothing is stored in the database, the backup or the export. A phone and a laptop each keep
  their own choice.
- **The card is a position, not a row id.** `at` is the 0-based place in the inbox order
  (`TransactionService.reviewInboxAt`: the same `where` and order as `reviewInbox`). An answered row leaves the inbox,
  so the answer redirects to the same `at` and the next row stands there; *Skip for now* is a plain link to `at + 1` and
  stores nothing (hard rule 10 is not touched, nothing is written by a GET). A sync between two requests may shift the
  place by a few rows; that is accepted.
- **A suggestion is never set without a tap.** *Yes, {category}* is a post of the suggested id. Nothing is selected
  ahead of time and a GET stores nothing.
- **Which categories are buttons** is `MostUsed.buttons`: the order of `top` (rows per category, then name, then id),
  minus the suggested one, at most six; *All categories…* is the seventh choice (DESIGN: seven choices at most). The
  keys 1 to 6 press them; the list's digits stay 1 to 9 (`MostUsed.top`, unchanged).
- **The group above the card** is `QueueGroup.pick` (pure, tested): rows of the first inbox page that look like
  transfers between own accounts (two or more) win; otherwise the counterparty with three or more inbox rows, ties to the
  newest. It is not stored and cannot be dismissed ("offered once" is read as one card above the queue).
- **The tabs** are `fragments :: todoTabs`, a `div role="navigation"` with its own name (a page has one `nav`), not
  `groupTabs`, which `NavigationGuardTest` keeps to the twelve group pages. A new guard check keeps `todoTabs` to the three
  templates of To do, once each. The counts are read only on To do pages, with the same sums as the overview; the menu
  count stays the inbox count (`MenuCounts` is not touched).
- **Keys** (script only): on the card Enter accepts while focus is on the heading, 1 to 6 pick, S skips; in the list
  the keys of #403 are unchanged (S there still means *Leave uncategorised*). After an answer the heading takes focus
  without scrolling (only when the address has `at`). The keys line is in the page with `hidden`; the script shows it and
  the stylesheet hides it below 64rem.
- **The rule offer** after an answer on the card is the link *Make it a rule* in the status line, to today's offer in
  the list: the offer code is reused unchanged and the card stays in the first screen.

## Tests that changed on purpose (hard rule 3)

- `ReviewPagesTest`: every test that read the list through `GET /review` now asks for `?view=list` (a plain `GET /review`
  is the card); `<li id="review-N">` is `<tr id="review-N">`; the page title is *To do* instead of *Review inbox*.
  Nothing else was loosened. The same `?view=list` in `PrivateExpensesPagesTest` and `DemoDataTest`.

## Left out (filed on their own)

The picture's *Up next* list and *done today* (#742), answering transfers, fixed costs and income inside the tabs (#743),
returning to To do after a split or a transfer mark on the transaction page (#744).
