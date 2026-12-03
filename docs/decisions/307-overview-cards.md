# 307: the overview as a card grid

The overview (`/`) is now the two headline numbers on top and five cards below them. HTML, CSS and one light read; no calculation changed,
no migration, no dependency, no script.

- **The grid** is `.cards` (CSS only): one column on a phone, two from 64rem, three from 90rem. Every cell has `min-width: 0`; a long
  account name wraps (`overflow-wrap: anywhere`) inside its card and does not widen the grid. The accounts card spans the full width.
  Cards are `<section class="card">` with an `<h2>` and a stable id: `needs-you`, `still-to-come`, `budgets-card`, `wealth-card`,
  `accounts-card`. The headlines (`#headlines`, the `headline` fragment) are unchanged and stay the first `<section>` on the page.
- **Needs you**: review inbox, transfer proposals, fixed-cost flags, consents ending (with Renew), stale accounts (`#attention`, a `<div>`
  as before), the forecast warning with its age. Each item is a line with a `!` (hidden from a screen reader, the words carry the meaning)
  and a left rule in `--attention`; the two warnings keep their stronger look. With none of them the card says "Nothing needs you": the
  card stays, the items are hidden.
  "Stale sources" means the stale-accounts list the overview always had; a stale after-tax or private-expenses source already carries its
  stale mark on the headline it feeds.
- **Still to come this month**: the fixed-costs `<details>` per scope as before, then the reservations per scope (`h3` now, they were `h2`).
  The note "shown beside the numbers above and not subtracted" is behind a `?` (`help` fragment). Empty: one line and links to both pages.
- **Budgets**: only the budgets near or over their limit, as before. Each has the existing words, the percentage as text and a bar: an
  `aria-hidden` inline `<svg>` with a `<rect width="N%">`, `N = BudgetViews.RowView.bar()` (0 to 100, integer, capped: over the limit is a
  full bar plus the word *Over the limit*). Not `style=` (tests refuse it) and not `<meter>` (cannot be themed for dark mode). What the
  spending rests on (`budgetBasis`) is behind *Details*. No budget near or over: "All budgets are on track" and a link.
- **Wealth**: net worth today with the age of the oldest balance counted and a stale mark, linking to `/wealth`; below it the runway line
  (`#runway-line`) as before. Net worth is a different number from the two headlines and is never shown inside them: it counts every
  active account of both scopes (decision 265), so with a business current account it can equal private plus business balances. The two
  headlines are never added.
  `NetWorthService.today()` returns the counted lines and `NetWorth.today(...)` without loading the daily history and the debt
  schedules; `wealth()` now builds on the same `countedLines()` and `items()`, so the two cannot drift (`NetWorthServiceTest`).
- **Accounts**: groups as before; *Sync now* (only when a bank is linked) with its hint behind a `?`.
- **Kept**: every message key and text of the old overview, and the element ids `attention`, `fixed-cost-flags`, `review-inbox`,
  `transfer-proposals`, `budget-attention`, `forecast-warning`, `runway-line`, `fixed-costs-<scope>`. No existing assertion was changed.
  The reservation group titles moved from `h2` to `h3` (no test looked at the tag).
- **Left to the older tests**: the consent-ends item and the fixed-cost-flags item are covered by `StalePagesTest` and `FixedCostsPagesTest`
  (ids and texts unchanged); `OverviewPagesTest` covers the rest and the empty card of each.
- New messages: `overview.needsYou*`, `overview.stillToCome*`, `overview.reservationsAll`, `overview.budgetsCard`, `overview.budgets.onTrack`,
  `overview.budgets.all`, `overview.wealthCard`, `overview.wealth.*`, `overview.fixedCostsNote.name`, `overview.syncNow.name`.
- Not here: the combined age badge (#364), monthly review folds (#362), folding explanations on other pages (#361), new "needs you" signals
  (#379), a net-worth chart on the overview (#380).
- **After the own review** (ui-checker): the runway line in the Wealth card keeps its link and stale mark, and what it rests on (`runwayAge`,
  which repeats the oldest balance and the caveats) is behind *Details*; at 90rem the accounts card spans two columns so the third
  column of the second row is not empty; links in the cards have a 44 px-ish target through padding.
