# 839: accessibility and reading check of every page (the hand walk)

Second slice of the M11 check (first slice: `731-accessibility-guards.md`). The rules are *Accessible* and *Easy to read* in
`docs/product/DESIGN.md`. This file is the result: what was looked at, how, what was found, and what was fixed or filed.

## Method

- The demo (`bash scripts/dev/demo.sh <port> <scenario>`) in all four scenarios (`full`, `empty`, `negative`, `stale`), each on its own temporary data
  folder. Pages: the 75 pages that answer a GET in the full demo (the list of `DemoDataTest.pagesToWalk()`; the ids came from links on the list pages).
- **A browser script** (Playwright, outside the repository, not committed: hard rule 2) loaded every page at 360 px and 1280 px, light and dark,
  with the system's *reduce motion* on, and recorded: the first Tab stop (must be the skip link), every Tab stop in order with its focus ring
  (computed outline or shadow), a trap (the same stop more than four times in a row), sideways scroll of the page, motion (a running animation or transition),
  console errors. Then 320 px wide (WCAG 1.4.10), the page at a 640 px viewport (200% zoom at 1280 px), and the text alone at 200%
  (`html { font-size: 200% }`) at 1280 px and at 360 px, for sideways scroll and clipped text. In `empty`, `negative` and `stale` the script ran on the twelve
  pages whose content depends on the scenario (`/`, `/review`, `/wealth`, `/runway`, `/monthly-review`, `/yearly-review`, `/accounts`, `/fixed-costs`,
  `/budgets`, `/goals`, `/forecast`, `/build-up/private`).
- A second script measured the size of every link, button and summary on the 75 pages at 360 px and 1280 px (24 px, WCAG 2.5.8).
- **The `ui-checker`** looked at full-page pictures (Read) at 360 px and 1280 px, light and dark, on 39 pages of the full demo and on 13 pages of each other
  scenario (first run), and on the other 36 pages of the full demo (second run), for clipping, overlap, contrast, colour alone, and the six *Easy to read* rules.
- Forms: each form with an empty required field was posted (validation switched off in the script) on the demo.
- *To do*: one answer was given in the browser (the count, the focus, the status line, the progress).
- Not done: a real screen reader (headings, landmarks and names were read from the markup and the guards of #731, not heard); JavaScript switched off
  (`docs/decisions/arch-local-script.md` and the guards hold it; not re-walked); a real phone. The owner's check after deploy (below) stays.

## Result in short

- **Keyboard**: on every page the first Tab stop is the skip link, the order is the order of the document (on *Today* at 1280 px the cards stand in columns,
  so the order goes down one column and then the next), no page traps focus, every stop shows a ring. A date field has four stops in Chromium (month, day,
  year, the calendar button); the calendar button shows the browser's own black ring, the field itself the app's 3 px ring. *Review* list and
  *Transactions* have 120+ stops (one link per row), which is what a list is.
- **Reduced motion**: no element animates or transitions on any page with *reduce motion* on.
- **Headings, landmarks, names**: one `h1` per page, no skipped level, one each of header, nav, main and footer, a named chart and control everywhere
  (the guards of #731 and the `ui-checker`).
- **Reflow and zoom**: nothing scrolled sideways at 360 px or 1280 px. At 320 px, nine pages did (11 to 28 px): fixed below. After the fixes none does
  (one page, `/settings/bank/consents/1`, reports 1 px with no element out of line: a rounding of the script, not a defect). At 200% zoom (640 px) and
  200% text at 1280 px: the yearly review scrolled sideways (fixed); two lines are cut on purpose (`clip-text`, the long description in the review list, which opens in
  a `<details>`), and a table head that is visually hidden at phone width (not text anyone reads) is reported as clipped by the script.
  200% text at **360 px** (a phone with a large font, stricter than the criterion): 41 pages scroll sideways: filed #844.
- **Colour alone**: statuses, signs, charts and tabs carry a word, a sign, a dash or a shape. Two exceptions: the pay-back pages, filed #849.
- **A count change in *To do***: an answer reloads the page with the next card; focus goes to the card's heading (`#current`, `tabindex="-1"`), a
  `role="status"` line says what was done (*Alex Sample: Groceries*, with the offer of a rule), the card says *1 of 23* and the menu's count went from 24 to 23
  (its figure also has a visible-hidden *waiting* text). Nothing changes without a page load, so no live region is needed.
- **An error tied to its field**: with an empty required field, fixed-cost, reservation, account, income and budget forms refuse with a `role="alert"`
  line, a *Go to the field* link, `aria-invalid="true"` and `aria-describedby` pointing at the message beside the field. The rule form refuses *Fill in at least one
  of counterparty, IBAN or description words* (a refusal about three fields at once, so no single field is marked; the message names them): pass.

## Fixed here (each in a commit with a test)

| Page | Found | Fix |
|---|---|---|
| `/`, `/monthly-review`, `/wealth`, `/yearly-review`, `/income`, `/accounts/1`, `/accounts/1/transactions`, `/transactions`, `/settings/sources` (9 at 320 px, 1 at 200% text) | The page scrolled sideways: labelled figures (*Progress: … of …*, *Received …*) and the consent line were `white-space: nowrap`, the scope switch was 11 px too wide, a transfer tag did not wrap | `.goal-row .amount` and `.amount.wraps` (class added in `yearly-review.html`, `monthly-review.html`, `income.html`) wrap at their spaces; `.bank-row .nowrap` wraps; `.transactions-table .tag` wraps; the scope switch keeps its words whole and gets less padding below 21rem (letting it wrap broke *Private* in the middle at 360 px: found and reverted in this PR). A single signed amount stays on one line |
| `/yearly-review`, `/income` | *Show the payments* (21 px) and the account link of a payment (20 px) were under the 24 px of WCAG 2.5.8 and no sentence surrounds them | `.row-detail a, .meta a`: `padding-block` of one step (29 px) |
| `/transactions` at 1280 px | *newest first* in the Date head overlapped *Counterparty* | the Date column is `8.5rem` (was `5.75rem`) |

Tests: `DesignGuardTest.aFigureThatCarriesWordsWrapsAtItsSpacesAndTheScopeSwitchFitsAt320` (reads the stylesheet and the three templates; it fails without
the fix), and `ReviewPagesTest.theCardAndTheEndedStateEachHaveExactlyOneElementWithTheIdCurrent` (it pins today's behaviour, it does not fail without a fix: nothing was wrong there).

## The three things the issue named

| Question | Verdict |
|---|---|
| `review-one.html` has `id="current"` on a `section` (line 32) and on the `h2` (line 46) | The two sit under conditions that exclude each other (`one == null and total gt 0` and `one != null`), so a rendered page has exactly one. Measured in the browser on the card and on the ended state: one each. `app.js` (the focus after an answer) and `DesignGuardTest.RING_OFF_TARGETS` depend on the id; **kept**. A test now renders both states and counts the id |
| `.advances-table td a { min-height: 0 }` "at phone width" | It is at `min-width: 64rem` (laptop width), not phone width; below that the link is `var(--tap)`. At 1280 px: 6 targets, smallest 61 x 31 px, one under the other; **passes** WCAG 2.5.8 (24 px) |
| `.table.transactions-table th.sortable a` (from 43.75rem) | At 1280 px: 6 targets, smallest 29 x 28 px, 15 px apart; **passes** 2.5.8 |
| `.table.transactions-table td a:not(.tag)` (from 43.75rem) | At 1280 px: 106 targets, smallest 113 x 31 px, 25 px apart; **passes** 2.5.8. Rows stay compact; a taller row is the owner's choice (#843) |

## Filed (new issues, no labels)

#843 taller dense-table rows (only if wanted) · #844 text at 200% on a phone · #845 five rough spots of the layout (*Today*, fixed costs, transactions,
history clean-up) · #846 *Easy to read* 2 (one cause warned several times) · #847 rules 3 and 6 (long notes, unexplained words) · #848 rule 1 (*Fixed costs: proposals*) · #849 pay-back pages
(sign and colour) · #850 rule 4 (about 60 and 50 radios, hidden search button) · #851 consistency and small items of the second batch.

None of them stops a page from meeting WCAG 2.2 AA as far as this walk can tell; the *Easy to read* rules are the product's own, not the standard's.

## Pages not walked

`/settings` (redirect), `/health` (not a page), `/settings/backup/restore/{token}`, `/accounts/{id}/clear-choices`, `/settings/bank/callback`,
`/reservations/{id}/link`: they need state the demo does not have; the template guards of #317 and #731 cover them, and nobody looked at them. Import preview and
confirm (`/accounts/{id}/import/preview` and `/confirm`) were walked by uploading a two-row file of fictional rows in the `stale` demo: one `h1`, named fields, one filled
button on the preview, no sideways scroll at 320 px, 26 Tab stops all with a ring; the report after the import has one `h1` and one filled button.

## Table: every page

Columns: scenarios looked at; Tab stops at 360 px / 1280 px; *Easy to read* rules 1 to 6 (a failing rule names its issue; *pass 1 to 6* is the
`ui-checker`'s reading); notes. Every row passed the scripted checks (skip link first, a ring at every stop, no trap, no motion with reduced motion, no
sideways scroll at 360 px, 1280 px, 320 px and at 200% zoom) after the fixes above.

| Page | Looked at | Tab stops | Easy to read | Notes |
|---|---|---|---|---|
| `/` | full, empty, negative, stale | 55 / 57 | fail: 2 #846, 6 #847; other rules pass | layout #845; 320 px reflow: fixed |
| `/build-up/private` | full, empty, negative, stale | 15 / 17 | pass 1 to 6 | - |
| `/build-up/business` | full | 19 / 21 | pass 1 to 6 | - |
| `/accounts` | full, empty, negative, stale | 34 / 36 | pass 1 to 6 | - |
| `/accounts/new` | full | 14 / 16 | pass 1 to 6 | - |
| `/transactions` | full | 110 / 162 | pass 1 to 6 | layout #845 (Date head overlap: fixed); 320 px reflow: fixed |
| `/review` | full, empty, negative, stale | 30 / 32 | pass 1 to 6 | - |
| `/review/accept-all` | full | 9 / 11 | fail: 3 #847; other rules pass | - |
| `/reservations` | full | 19 / 21 | pass 1 to 6 | - |
| `/reservations/new` | full | 18 / 20 | pass 1 to 6 | - |
| `/fixed-costs` | full, empty, negative, stale | 33 / 35 | pass 1 to 6 | layout #845 |
| `/fixed-costs/new` | full | 19 / 21 | pass 1 to 6 | - |
| `/income` | full | 23 / 25 | fail: 3 #847; other rules pass | link size / reflow: fixed |
| `/income/new` | full | 23 / 25 | pass 1 to 6 | - |
| `/advances` | full | 21 / 23 | pass 1 to 6 | - |
| `/budgets` | full, empty, negative, stale | 21 / 23 | pass 1 to 6 | - |
| `/budgets/new` | full | 12 / 14 | pass 1 to 6 | - |
| `/forecast` | full, empty, negative, stale | 29 / 31 | fail: 3 #847; other rules pass | - |
| `/monthly-review` | full, empty, negative, stale | 40 / 42 | fail: 2 #846, 3 #847; other rules pass | 320 px reflow: fixed |
| `/yearly-review` | full, empty, negative, stale | 45 / 47 | fail: 2 #846, 3 #847; other rules pass | link size / reflow: fixed; 320 px reflow: fixed |
| `/wealth` | full, empty, negative, stale | 50 / 52 | fail: 2 #846, 3 #847; other rules pass | 320 px reflow: fixed |
| `/goals` | full, empty, negative, stale | 20 / 22 | pass 1 to 6 | - |
| `/runway` | full, empty, negative, stale | 30 / 32 | fail: 2 #846, 3 #847; other rules pass | - |
| `/categories` | full | 38 / 40 | pass 1 to 6 | - |
| `/rules` | full | 34 / 36 | pass 1 to 6 | - |
| `/rules/new` | full | 14 / 16 | pass 1 to 6 | - |
| `/history-cleanup` | full | 44 / 46 | fail: 3 #847; other rules pass | layout #845 |
| `/transfers/proposals` | full | 17 / 19 | pass 1 to 6 | - |
| `/transfers/own-ibans` | full | 21 / 23 | pass 1 to 6 | - |
| `/settings/sources` | full | 30 / 32 | fail: 5 #851, 6 #847; other rules pass | 320 px reflow: fixed; consent line wraps: fixed |
| `/settings/notifications` | full | 17 / 19 | pass 1 to 6 | - |
| `/settings/backup` | full | 17 / 19 | fail: 3 #847; other rules pass | - |
| `/settings/appearance` | full | 14 / 16 | pass 1 to 6 | - |
| `/settings/bank/link` | full | 8 / 10 | pass 1 to 6 | - |
| `/settings/bank/link?country=NL` | full | 10 / 12 | fail: 3 #847; other rules pass | - |
| `/settings/sources?tab=bank` | full | 30 / 32 | fail: 3 #847, 5 #851, 6 #847; other rules pass | 320 px reflow: fixed; consent line wraps: fixed |
| `/review?view=list` | full | 152 / 154 | pass 1 to 6 | - |
| `/review/transfers` | full | 19 / 21 | pass 1 to 6 | - |
| `/review/fixed-costs` | full | 20 / 22 | pass 1 to 6 | - |
| `/review/income` | full | 13 / 15 | pass 1 to 6 | - |
| `/review/several` | full | 25 / 27 | fail: 3 #847, 5 #851; other rules pass | - |
| `/splits/review` | full | 7 / 9 | pass 1 to 6 | - |
| `/fixed-costs/proposals` | full | 14 / 16 | fail: 1 #848; other rules pass | - |
| `/fixed-costs/categories` | full | 8 / 10 | fail: 3 #847, 5 #851; other rules pass | - |
| `/income/proposals` | full | 11 / 13 | pass 1 to 6 | - |
| `/rules/apply` | full | 9 / 11 | pass 1 to 6 | - |
| `/rules/clear-limits` | full | 8 / 10 | fail: 3 #847, 6 #847; other rules pass | - |
| `/settings/after-tax/old-history/remove` | full | 8 / 10 | pass 1 to 6 | - |
| `/settings/private-expenses/old-source/another` | full | 8 / 10 | pass 1 to 6 | - |
| `/accounts/1` | full | 29 / 31 | fail: 6 #847; other rules pass | 320 px reflow: fixed; consent line wraps: fixed |
| `/accounts/1/edit` | full | 13 / 15 | fail: 6 #847; other rules pass | - |
| `/accounts/1/transactions` | full | 104 / 106 | pass 1 to 6 | 320 px reflow: fixed |
| `/accounts/1/balances` | full | 43 / 45 | pass 1 to 6 | - |
| `/accounts/1/setup` | full | 12 / 14 | pass 1 to 6 | - |
| `/accounts/2/import` | full | 11 / 13 | fail: 3 #847; other rules pass | - |
| `/transactions/422` | full | 16 / 18 | pass 1 to 6 | - |
| `/transactions/422/split` | full | 23 / 25 | fail: 3 #847, 6 #847; other rules pass | - |
| `/transactions/422/payback` | full | 8 / 10 | pass 1 to 6 | sign by colour, filed #849 |
| `/reservations/3/edit` | full | 20 / 22 | fail: 6 #847; other rules pass | - |
| `/reservations/3/close` | full | 21 / 23 | fail: 4 #850; other rules pass | - |
| `/fixed-costs/4` | full | 18 / 20 | pass 1 to 6 | - |
| `/fixed-costs/4/edit` | full | 24 / 26 | fail: 3 #847, 6 #847; other rules pass | - |
| `/fixed-costs/4/match` | full | 10 / 12 | fail: 4 #850; other rules pass | - |
| `/income/2/edit` | full | 24 / 26 | fail: 6 #847; other rules pass | - |
| `/goals/5/edit` | full | 21 / 23 | fail: 5 #851; other rules pass | - |
| `/categories/13/merge` | full | 10 / 12 | fail: 2 #846, 3 #847, 5 #851; other rules pass | - |
| `/rules/1/edit` | full | 19 / 21 | fail: 3 #847, 6 #847; other rules pass | - |
| `/rules/1/delete` | full | 9 / 11 | fail: 5 #851; other rules pass | - |
| `/advances/1/payback` | full | 12 / 14 | fail: 3 #847, 5 #851; other rules pass | sign by colour, filed #849 |
| `/advances/1/write-off` | full | 10 / 12 | fail: 3 #847; other rules pass | - |
| `/review/counterparty/176` | full | 12 / 14 | fail: 3 #847, 5 #851; other rules pass | - |
| `/history-cleanup/group/413` | full | 33 / 35 | fail: 3 #847, 5 #851; other rules pass | - |
| `/transfers/own-ibans/1/edit` | full | 11 / 13 | fail: 3 #847, 6 #847; other rules pass | - |
| `/settings/bank/consents/1` | full | 15 / 17 | fail: 3 #847; other rules pass | - |
| `/settings/bank/consents/2` | full | 10 / 12 | fail: 5 #851; other rules pass | - |

## Owner, after deploy

Tab through *Today*, categorise one row in *To do* and add a fixed cost, by keyboard and with a screen reader, on a phone and a laptop; and read with the
script switched off. This walk could not hear a screen reader.
