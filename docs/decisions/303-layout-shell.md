# 303: layout shell and grouped menu

The pages got one new shell: a fixed menu on the left from 64rem, a bar at the bottom below it. HTML and CSS only.

- **One `<nav>`, one copy of the menu** (`fragments.html`). The guard that allows exactly one `<nav>` stays, and so does "exactly one
  `aria-current="page"`". CSS decides what shows: a laptop shows the sidebar, a phone the bar (Home, Inbox, Transactions, Plan, More).
- **More and Plan open the same menu as a sheet through `:target`** (`#menu`, `#menu-plan`; `.menu:target`, `.menu:has(:target)`), Close links
  to `#content`. A `<details>` cannot be open on a laptop and closed on a phone without script, so it was not used.
- **Marks.** The current page's link keeps `aria-current="page"`; the label of its group gets `aria-current="true"`. Both also get a shape (a
  rule under the entry and a boxed background), not only colour. The Plan entry exists twice in the HTML (the bar's link and the group label);
  only one of the two is displayed at any width.
- **The nav sits before `<main id="content">`**, not inside it, so it is a landmark of its own; the first link of the nav is "Skip to content".
  A guard test checks every template.
- **Inbox count** comes from the `menu` bean (`MenuCounts.inboxCount()`, the number the overview shows), read by the fragment as
  `@menu.inboxCount()`: it runs only when a page with the menu is rendered, and a `DataAccessException` leaves the menu without a count (one
  log line, no data) instead of breaking the page. It is a count of rows, so it carries no age (as decision 92).
- **`current` values.** New `inbox` for the review pages; the categories, rules, own-IBANs and transfer-proposal pages now mark Settings, which
  is where the hub puts them; `overview` is "Home". Settings starts with a list of links to its sections (`/settings`, `.hub`).
- **Forms** keep 40rem (`main.narrow`); the 44rem limit on every other page is gone.
- **Changed assertions** (the spec asked for them): the build-up page's mark reads "Home" instead of "Overview"
  (`LayoutPagesTest`), and the link to Categories is checked on `/settings` instead of `/` (`CategoriesPagesTest`).
- Left for later rows: entries for Advances (#156), History clean-up (#311) and Notifications (#318); Settings expanded inside the menu (#353).
- Without script, Close sets the address to `#content`, so Back reopens the sheet (`#menu`); the sheet cannot lock the page behind it or close on Esc.
- At 360 px the bar's labels may wrap and the Inbox count sits in the corner of its cell; the sheet rules apply below 64rem only.
