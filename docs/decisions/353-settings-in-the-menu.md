# 353: the Settings sections inside the menu

The owner decided (planning round 5, `plan-round-5.md`): the menu shows the Settings sections as a group, as *Menu* in `docs/product/PRODUCT.md` lists them. HTML and CSS
only; no route, page or setting changed.

- **A group like Plan.** The Settings `<li>` is now `menu-group menu-settings`: its own link (the hub, `/settings`) first, then one list with *Categories and
  rules* (`/categories`), *History clean-up*, *Transfers and own IBANs* (`/transfers/own-ibans`), *Bank links* (`/settings#bank`), *Sources* (`/settings#after-tax`),
  *Notifications* and *Backup and export*. On a laptop it stays at the bottom of the sidebar, expanded; on a phone it is in the sheet that *More* opens (the bar
  keeps its five entries). Still one `<nav>`, one copy of the menu, no script.
- **Only the Settings link is marked.** Every Settings page passes `nav('settings')` (decision 303), so the entry that says where you are is the *Settings* link
  (`aria-current="page"`). The section entries are not marked: a hash link has no page of its own, and the pages that are one (`/categories`, `/history-cleanup`,
  `/transfers/own-ibans`) would need each its own `current` value and a second mark. Exactly one `aria-current="page"` per page stays true.
- **One entry per section of PRODUCT's list.** *Sources* points to the first of the three source sections on `/settings` (after-tax, private-expenses,
  business fixed costs); the hub on `/settings` still lists each. *Categories and rules* points to `/categories`, which links to the rules; the rules, *Theme* and *Proposed transfers* stay
  in the hub (`/settings`), which every Settings entry is one tap from. The inbox start date (#391) is the next line of both.
- **Assertion changed (hard rule 3, the spec changes the menu):** `LayoutPagesTest.theMenuListsEveryEntryInOrderWithTheSkipLinkFirst` lists the seven new links
  between *Settings* and *More*. New test: the group and its sections.
