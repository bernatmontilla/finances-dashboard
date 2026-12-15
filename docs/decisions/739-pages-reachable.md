# 739: pages reachable only from inside another page

Follow-up of #723. `docs/product/PRODUCT.md` says no page is reachable only from inside another,
forms and detail pages excepted. #723 left six kinds of pages out of the menu. Checked against the
code after #724, #725, #730 and #743:

| Page | Reached from | Verdict |
|---|---|---|
| Build-ups `/build-up/{slug}` | Today's headline block, Wealth | Detail page of a headline number. No change. |
| Import `/accounts/{id}/import` (+ preview, report) | the account's page | Form flow of one account. No change. |
| Bank `/settings/bank/link`, `/settings/bank/consents/{id}` | Settings, *Bank and sources* tab; the account page | Form and detail page of that tab (#730). No change. |
| `/rules`, `/history-cleanup` | pages of the Settings tab *Categories and rules* | Covered by #730 (`NavigationGuardTest.SETTINGS_PAGES`). No change. |
| `/transfers/proposals` | Settings tab *Transfers and own IBANs*, the transactions *transfers* filter, To do's *Transfers* tab | Gap: To do linked it only while a pair waited. Now always. |
| Split review `/splits/review` | only Today's need card, while the count is above 0 | Gap: To do, "everything that needs me", did not show it. Now it does. |

## What was decided

- **No new tab and no new menu entry.** DESIGN.md fixes To do's four tabs. Split review is a detail
  page of To do's *Categorise* tab, as `/fixed-costs/proposals` is a detail of the *Fixed costs* tab.
- **The line sits in the `inboxFacts` fragment**, so the card view and the list view show it from
  one place, with the existing message `overview.splitReview` (the same words as Today).
- **The split review page marks To do** (`nav('inbox')`) and has a back link to `/review`.
- **The Transfers tab always links `/transfers/proposals`**, whether or not a pair waits: *Propose
  again* for rejected pairs stays one tap from the tab. The page itself keeps its Settings mark and
  no tabs (#730).
- A GET stores nothing. The split count is read only on To do pages; the menu's To do count and
  Today's need card are untouched.

## Left out

- A guard test that every `@GetMapping` page is in the menu, in tabs, or on a list of forms and
  detail pages (#790).
- A sub-row *Categories · Rules · History clean-up* in Settings (#791).
