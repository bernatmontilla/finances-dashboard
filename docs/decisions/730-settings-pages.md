# 730: Settings as a group of short pages (M11)

Issue #730 (`docs/product/DESIGN.md`: *Tabs*, *Table*, *A form*, *Easy to read*). Where things are and how they look changes; no setting,
route of a POST, field name, value, default or validation rule, figure or age changes.

## The pages

| Tab | Address | Holds |
|---|---|---|
| Categories and rules | `/categories` (also `/rules`, `/history-cleanup`) | as before, with the tabs |
| Transfers and own IBANs | `/transfers/own-ibans` | as before, with the tabs and a link to the proposed transfers |
| Bank and sources | `/settings/sources` | `#bank`, `#after-tax`, `#private-expenses`, `#business-fixed-costs`, `#forecast` |
| Notifications | `/settings/notifications` | `#notifications` |
| Backup and export | `/settings/backup` | `#backup` |
| Appearance | `/settings/appearance` | the theme |

- `GET /settings` answers 302 to `/categories` and ignores the old query. Every redirect inside the app, every link, and the click path of
  every new notification names the page that holds the section (`NavigationGuardTest` refuses `/settings#` in `src/main`).
- **Old links** (a bookmark, a notification already sent): the browser keeps the fragment across the redirect, so `/settings#notifications`
  lands on `/categories#notifications`. The tabs carry `data-moved-<section>` (written by the server) and `app.js` sends the browser to the
  page that holds the section, unless it is already there. Without the script the owner lands on the first page, one tap from the tab.
- **Tabs**: fragment `settingsTabs(current)`, once on each of the eight pages that are a tab (`NavigationGuardTest`). Forms, confirm pages,
  `/transfers/proposals`, the bank link and consent pages have none. The menu entry *Settings* carries `aria-current="true"` on every
  page of Settings, like the other groups; the tab carries the one `"page"` (this ends the stop-gap of `723-menu-and-tabs.md`).
  The menu's sub-list is the six tabs, so the test notification is two taps away (Settings, Notifications).
- **Page shape**: `h1`, tabs, one `p.purpose`, then one card per section (`main.sections > section`, the `.card` look). A source shows its
  state first (configured, token present or absent, its age with the `stale` fragment, the last fetch); what changes something
  (*Test*, *Fetch everything*, the forecast field, the notification settings form) is behind one `details` *Change*, which opens when a
  field of it was refused. The test notification button, a source-change question and the held-back confirm of private expenses stay open.
- **Run lists** (bank runs, the three fetch lists, sent notifications) are `table.table.runs-table` with column heads, behind the
  existing `Show N entries` fold; business fixed costs is folded now too. The failure text keeps `source-status` (`RunListGuardTest` reads the tables).
- **Forms** follow `728-one-form-pattern.md`: hints are `p.field-hint` named by `aria-describedby`, `.secondary` is `.outlined`,
  `button.danger` is `button.destructive`, one filled button per form, the theme is the `choices` fragment (same `name` and values).
  The exemption `EXEMPT_UNTIL_730` of `FormStyleGuardTest` is gone.
- **Bank consent page**: back link to `/settings/sources#bank` at the top; its state comes before the account lists. Renew from *Today*
  is unchanged. `/settings/bank/callback` (registered with Enable Banking) is unchanged.
- **Restore**: the same typed word and consequence sentence; back and cancel go to `/settings/backup`.

## Tests changed on purpose (hard rule 3)

- The address of `/settings` in every page test that read a section of the old page: now the page that holds it (sources, notifications,
  backup, appearance); redirect expectations name the new page (and keep their anchors).
- `LayoutPagesTest`: the menu's hrefs and Settings sub-list; Settings is `"true"` and its tab `"page"` (was `"page"` on Settings);
  the old *settingsStartsWithLinksToItsSections* is replaced by a test of the redirect and the tabs.
- `FormStyleGuardTest`: the Settings exemption is removed (the guard is stricter). `RunListGuardTest` reads the four new templates and the tables.
- `ThemePagesTest` (radio boxes of `choices`), `FormStylePagesTest` (tabs before the purpose line; run lists are tables),
  `HistoryCleanupPagesTest` and `CategoriesPagesTest` (the tab marks the page, not the menu), `ForecastWarningSettingsPagesTest`
  (`href="#forecast"` came from the hub, which is gone), `NotificationSettingsPagesTest` and `NotificationNotConfiguredPagesTest` (no hub link; the not-configured test now refuses a form action to the page, since the tab row links to it). The private-network warning of the channel stays outside the *Change* fold.
- `DemoDataTest` lists the four new pages.

## Left out

An old `/settings#…` link reaches its page only with the script (#780). The pages beyond their tabs keep their look (#781).

## After the own review

- The channel's private-network warning stays outside the *Change* fold (hard rule 7: it was always visible).
- From 64rem the sections of *Bank and sources* and the list of categories sit in two columns, so the laptop pages are shorter
  (the `ui-checker` measured 3223 and 3376 px before). Not measured again after this change.
- The Appearance page's heading is *Appearance*, as its tab.
- Not done: a cue that the tab row scrolls on a phone; the row layout of *History clean-up* (not part of this issue).
