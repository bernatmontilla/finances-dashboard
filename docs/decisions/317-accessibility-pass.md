# 317: accessibility pass over every page

Part of M6 *simple and clear*. The rule is *Accessible* in `docs/product/PRODUCT.md` (WCAG 2.2 AA).

## The shell

- The `nav(current)` fragment is now a `<header class="site-header">` (the banner landmark) that wraps the one
  `<nav id="menu">`, whose first link stays the skip link (`LayoutPagesTest` reads the menu from `<nav` and expects it first). Pages still write `<nav th:replace="~{fragments :: nav('…')}">`. The header has no box of its own, so the bar and the sidebar look as before. The skip link, when it takes focus, gets its own 44 px box (`.skip-link:focus`). There is still exactly one `<nav>` in `fragments.html` (a second one is picked by `~{fragments :: nav}` too).
- The footer moved from the end of `<main>` to right after `</main>` on all 48 pages, so it is the `contentinfo` landmark. `main` lost its 5.5rem
  bottom padding (room for the bar); the footer carries it now (below 64rem), with the same side margin as `main`.

## What is guarded

- `AccessibilityGuardTest` (templates, by reading): every `input` (not hidden, submit, button, image, reset), `select` and `textarea` has a label that
  names it (a `for`/`th:for` equal to its `id`/`th:id` in the same file, a wrapping `<label>`, `aria-label` or `aria-labelledby`); every page uses
  `pageHead`, `nav(`, `<main id="content">` and has `fragments :: footer` after `</main>`; `fragments.html` has the `<header>`, the skip link as the first link of the `<nav>` before the menu list, and one `<nav>`. Event-handler attributes stay with `GuardTest.scriptProblems`.
- `DemoDataTest.everyPageHasOneHeadingTheLandmarksInOrderAndNoSkippedHeadingLevel` renders 41 pages of the demo set and the error page and applies
  `PageStructure` (tested on its own in `PageStructureTest`): one `h1`; one `header`, `nav`, `main`, `footer` in that order with the footer after `</main>`;
  no heading that goes down by more than one level; every `svg` is named (`role="img"` and a label), or hidden and then either a bar whose figures are
  written beside it (class says `bar`) or inside a `<figure>` with a `<figcaption>`. Pages reached only by POST or a one-time token (import preview, report,
  restore confirm, rules apply) and `/settings/bank/link` (needs a bank in the query) are covered by the template guards only.

## Keyboard walk and tap targets (not guarded: a person, or a browser, checks them)

Walked with a script that drives Chromium through the demo (`scripts/dev/demo.sh`): 30 pages (every menu page, the add and edit forms, an account and a
transaction page) at 360 px and 1280 px, light and dark, 120 views. Per view: the first Tab is the skip link and the next Tab after it lands in `main`;
every stop has a focus indicator and a size; no horizontal scrolling; the footer text is above the bottom bar at 360 px; every control and every link that
stands alone is at least 44 px tall.

Found, and fixed here:
- Buttons were 40 px, inputs and selects 40 to 43 px: now `min-height: 2.75rem`.
- Every `summary` that was not a badge was 24 to 42 px: now 44 px (padding `0.625rem`, off the step scale on purpose).
- Checkbox and radio labels were 24 px: the label is a 44 px flex row.
- Links on their own line (needs list, rows, counterparty and category cells, sort links, `.actions` links, pagers, link buttons) were 21 to 37 px: 44 px.
- At 64rem and up, the dense tables (transactions, review, advances) keep compact cells (about 31 px, links padded) because a mouse is the likely device
  there and WCAG 2.2 AA asks 24 px (2.5.8); the sort links in the header were 21 px and now have padding (31 px). Below 64rem every one is 44 px.
- Links that are a whole heading, paragraph or list item ("Back to …", the headline titles) were 20 px: `padding-block` of one step (the target grows, the text does not move).
- Focus: nothing found missing; the skip link was shown without padding and is now a boxed 44 px link, and below 64rem it shows at the top of the screen instead of over the bottom bar.
- The footer lines up with the reading width of a form page (`main.narrow + .footer`), and keeps its room for the bar only below 64rem.
- Colour alone: nothing new found (stale marks, "near the limit", the current page and amounts keep a sign or a word).

Left for the owner after deploy: tab through the overview, the inbox and one form on the phone and the laptop, and with a real screen reader.

A known flake that is not from this change: `DemoDataTest.theEnvironmentOfTheCallerNeverReachesTheDemo` can fail with `SQLITE_BUSY` in its child
process (the start-up catch-up thread against the demo fill); it passed on the next run, with and without this change.
