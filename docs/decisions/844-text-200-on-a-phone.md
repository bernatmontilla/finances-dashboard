# 844: text at 200% on a phone

Issue #844, found in the hand walk of #839 (`docs/decisions/839-accessibility-check.md`, *Reflow and zoom*): with `html { font-size: 200% }` at 360 px, 41 of
75 demo pages scrolled sideways. WCAG AA is met (zoom to 200% and reflow at 320 px pass); this is the stricter case of a person who sets a large font on
the phone.

## Why a media query could not do it

At 200% text a card holds a list about 7 rem wide (238 px). A media query in `rem` still counts the browser's own 16 px, so every phone rule (`29.99rem`,
`21rem`, `48rem`) believes the screen is as wide as it was. The layout therefore gives way by the width of the list or card itself: a **container query**
(`rem` inside `@container` is the page's real root size). The containers are `ul.rows`, `ul.date-rows`, `.headline-main`, `.summary-card`,
`.transaction-summary` and the new `.balance-history-wrap`. The thresholds (14 rem, 16 rem, 19.5 rem) are chosen so that a list, a card or a date row never is that narrow at normal text on a 320 px phone. The pages
at 100% were compared element by element (positions and sizes) with `main` before this change: 41 pages at 320, 360 and 1280 px. What differs is one line
or two where a phrase now wraps at a space instead of running past its column (a few pages, 2 to 41 px taller), and the balance history at **320 px**, which
is a block per row there on purpose: on `main` that page is 339 px wide at 320 px and 100% text (19 px of sideways scroll), so it was not clean there either.
Nothing differs at 360 px and above except such phrases. The owner may want to confirm the stacked history at 320 px. The big numbers keep their size at normal
text: the 17cqi cap is inside the 14 rem container query. `.scope-total .amount` is `min(1.5rem, 8vw)`: the same size up to 320 px wide, smaller only when the
text is enlarged.

## Causes found (the confirmed element, not the issue's list)

Confirmed in the browser by hiding elements until the page stopped scrolling (`scrollWidth`), not from the issue's list alone.

| Cause | Where | Fix |
|---|---|---|
| A list row whose amount is wider than half the row (`fit-content(50%)`, `nowrap`) | `ul.rows > li` (wealth, accounts, runway, reservations, build-up, history) | under 14 rem the amount goes under the name (`@container`), like `.account-rows` |
| A date row: tile, name, amount and arrow in one line | `.date-row` (*Today*, fixed costs) | under 16 rem: the tile and the arrow on the first line, the name under it, the amount under that |
| The big numbers (`.headline-number`, `.summary-number`, `.transaction-amount`) are 3 rem or 2.5 rem of a doubled root | `/`, `/fixed-costs`, `/income`, `/forecast`, a transaction | in a card under 14 rem: `min(<size>, 17cqi)`, at most the size they had and never wider than the card |
| The scope switch with its words kept whole | *Today* | under 16 rem `.scope-switch` wraps between the options (a wrapped switch keeps one border, the card radius); `.scope-switch a` keeps `nowrap` |
| `select` with `min-width: 12rem` | every form | `min-width: min(12rem, 100%)` (still 12 rem at normal text) |
| The text span of a `label.check` | filters, forms, notifications | `min-width: 0; overflow-wrap: break-word` |
| A date with words in a `.nowrap` span (*expected 25 November 2026*) | fixed cost, budgets, proposals, forecast | `inline-block`, `max-width: 100%`, normal white space: it moves to the next line whole, and breaks at its spaces only if the line itself is too narrow. `p.nowrap` and `a.nowrap` wrap normally (a link is not made a block: its padding is written for an inline link) |
| A figure that carries words (*Reserved €300.00 of €1,200.00*, *owes €23,200.00*, *Balance: €12,500.00*, *Per month: …*) | `.row-detail`, `.goal-block`, `.budgets .balance`, `.decision-name`, `p.scope-total` (the balance of an account is a `div.scope-total` with the figure alone and stays on one line), `.amount.owed`, `dl.fields dd.amount`, year categories, the reserved-so-far line of a reservation | `white-space: normal`, the same idea as `.amount.wraps` (#839). A single amount has no space and stays on one line; `.amount { white-space: nowrap }` is unchanged |
| The budget line of *Today*: the bar had `flex: 1 1 10rem` of a doubled root (320 px) in a card of 238 px | `/` | `flex: 1 1 min(10rem, 100%)` and `max-width: 100%` for the parts of a budget row |
| The balance history: three columns that cannot be narrower than their words | `/accounts/N/balances` | under 19.5 rem each row is a block, in CSS only: the markup is pinned by `AccountsPagesTest` (`<table class="balance-history">`, `<tr>`), so it gets no `role` attributes as `transactionsTable` has, and a browser that drops table meaning for a `display: block` table (older Safari) reads these rows as plain text at that width (the owner may want the roles, with the two tests changed: not done here, rule 3); at 320 px and 100% text the table was 19 px too wide in an earlier state of this change, so the same rule serves that case |

Left as it was: `.amount` and `.scope-switch a` keep `white-space: nowrap`; the `@media (max-width: 21rem)` padding rule; `overflow-wrap: anywhere` of
long names; every existing assertion.

## Result of the re-walk

`html { font-size: 200% }` injected, 360 px wide, Playwright from the cloud image (not committed: hard rule 2), every page reached from `/` by its links, two
pages per kind of address (102 pages of the full demo, among them `/`, `/fixed-costs`, `/wealth`, `/goals`, `/income/new`, `/fixed-costs/new`,
`/settings/sources`; each of them was reached and none left out): `document.documentElement.scrollWidth <= innerWidth + 1` on **all 102**, in light and in dark.

The same on the twelve scenario pages of #839 in `empty`, `negative` and `stale` (light and dark, and at 100% and 320 px): none scrolls sideways.
Normal text: 320 px, 360 px and a 640 px viewport, all 102 pages: none scrolls sideways.

Not covered: 200% text at 320 px (`/monthly-review` and `/yearly-review` scroll 26 px: the year table of the review), and 200% text at 1280 px on
`/history-cleanup` (desktop layout with a media query of the browser's 16 px). Neither is the case of this issue (a phone at 360 px).

The check is a guard test that reads the stylesheet (`DesignGuardTest.textAt200PercentOnAPhoneNeverMakesAPageScrollSideways`), one line per cause; a
committed browser test would need a browser as a dependency: #869.

## Seen by the `ui-checker` and left for another issue

At 200% text on a phone nothing scrolls sideways any more, but the following is rough (found by looking at the pages, all of it was there before and is not
a sideways scroll): the fixed bottom menu's five tabs overlap each other's labels; a word that is longer than its narrow column still breaks (the global
`overflow-wrap: anywhere`: *Repeating* in the radio labels of `/income/new`); a `select` whose option is wider than the card is cut at its right edge; the
chip strips of the sub-navigation are scrolled with the active chip off screen; the two-line minus sign of a negative amount can end a line (a hyphen break
before `€`). Filed as #871.

## Review in CI (one round)

The review blocked on a plain figure (`-€12.34`, an ASCII hyphen) that could end a line after its minus when its selector set `white-space: normal`. Agreed and fixed:
only elements whose text has words around the figure are in that list; `main p > .amount`, `.decision-name .amount`, `.history-groups .amount`,
`.several-rows .amount` and `.owed-people .amount` (plain figures) are out and keep `nowrap`, and `DesignGuardTest` refuses those selectors. The forecast line was
one nowrap-less span "date: amount": it is now the date (a `.nowrap` block) and the amount (`.amount`) apart, so the minus never ends a line. Not done: a word joiner in
`Money.format` (it would change every text with an amount: its own decision, #871).

## The guard checks rules, not text (build fix after the re-check)

`DesignGuardTest` refused the plain-figure selectors with `doesNotContain(selector)` on the whole stylesheet, so `.decision-card .decision-name .amount { display: block; font-weight: 600; }` (a block rule, no `white-space`) failed it, although that figure keeps the `nowrap` of `.amount`. The stylesheet is right (`.decision-name .amount` holds a bare figure and must stay on one line); the guard was too coarse. It now looks at each rule whose selector contains a plain-figure selector and refuses `white-space: normal` in it. Same strength where it matters: such a rule can still not make a plain figure wrap.

Left for #871, as the review said they are not blocking: `dl.fields dd.amount`, `.row-detail .amount` and `.reservation-standing .amount` (every value they show today is zero or more, and narrowing them needs the 200% / 360 px re-walk that this environment cannot do) and `table.balance-history .amount` (older than this PR).
