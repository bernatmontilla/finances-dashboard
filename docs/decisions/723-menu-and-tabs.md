# 723: the menu: seven entries, a top bar, tabs per group

Issue #723 (M11). The left menu and its full-screen sheet are replaced by the seven entries of *Look and use*
(`docs/product/PRODUCT.md`). No URL and no figure changes.

## What it is

- **One `<nav>`, still in the header.** `nav(current)` keeps the skip link first and one list. From 64rem the list is a bar at the
  top (Today, To do with its count, Transactions, Plan, Wealth, Reports, Settings at the right) and `main` is centred below it
  (`--page-width`, 80rem). Below 64rem it is the bottom bar (Today, To do, Transactions, Plan, More); *More* opens, through `:target`
  and without script, a sheet with Wealth, Reports and Settings and their pages (`Close` returns). Every page of today's menu is at most
  two taps away: an entry then a tab or a Settings link on a laptop; Plan then a tab, or More then a link, on a phone.
- **Tabs are a second landmark but not a second `<nav>`.** `fragments :: groupTabs(current)` is `<div class="tabs" role="navigation"
  aria-label=…>` (#722's `.tabs` part): `AccessibilityGuardTest` and `PageStructure` allow exactly one `<nav>` per page. The twelve
  list pages of Plan, Wealth and Reports include it right after their `h1`; a form or a detail page has none and only marks its group.
  `NavigationGuardTest` reads the templates for this (twelve pages, once each, no other template).
- **Marks.** Today, To do and Transactions: `aria-current="page"` on their page (forms and detail pages of it too, as before). A group entry
  (Plan, Wealth, Reports): `aria-current="true"` on every page of the group. The tab of the page: `"page"`, so a page still has at most one
  `"page"`. The sheet's sub-links carry no mark.
- **Names.** Only message values: *Today*, *To do*, *Reserved* (menu and the page's title). Keys, `current` values, classes and Java names keep
  home/inbox/reservations (*Words* in PRODUCT.md). The overview's and the review page's own titles wait for their issues.

- **More is marked** (`aria-current="true"`) on the pages that sit behind it on a phone (Wealth, Reports, Settings), so the bottom bar always shows where
  you are. The one local script brings the current tab to the middle of the tabs row (the row scrolls inside itself at 360 px); without the script the row
  opens at its start.

## Differences from the spec (assumptions)

- **Settings is `aria-current="page"` on every page of Settings**, not `"true"` on its sub-pages. All 18 Settings templates pass `nav('settings')`, so
  the menu cannot tell `/settings` from `/categories` without changing every template's argument, which the spec forbids; the behaviour before
  was the same. The sub-pages of Settings have no tabs (they come with #730), so there is no second `"page"` mark.
- **The menu test lists `/wealth` twice** (the Wealth entry and its first page, Net worth); same for `/monthly-review`.
- **Plan has no sub-list in the menu**: its pages are the tabs, and the phone bar has Plan itself (to `/budgets`).

## Tests that change on purpose (hard rule 3)

`LayoutPagesTest`: `theMenuListsEveryEntryInOrderWithTheSkipLinkFirst` (new order, no `#menu-plan`),
`aFormAndTheBuildUpMarkTheSectionTheyBelongTo` (a form has no `"page"` mark, its group is `"true"`; the build-up marks *Today*),
`theSettingsSectionsAreAGroupOfTheMenu…` (class list of the entry), `thePageAndItsGroupAreMarked` (a group entry is a link marked `"true"`; Settings
marks `"page"` on all its pages). `ReservationsPagesTest`: the link is a tab named *Reserved* on `/budgets`, no longer in the menu on `/`.
`IncomePagesTest.theNavigationShowsIncomeAndMarksTheCurrentPage` (Income is a tab on `/budgets`, no longer in the menu; the new-income form has no tab, Plan is `"true"`), `AdvancesPagesTest.withNoAdvances…` (the Plan mark is a link).
Added: `everyListPageOfAGroupHasItsTabsWithItsOwnTabMarked`, `theMenuNamesTheOldPagesByTheirNewNames`, `NavigationGuardTest`.
No guard was loosened; `--menu-width` stays defined (the guard requires it) but is no longer used.
