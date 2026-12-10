# #577 Choosing several rows: keep the mode when paging, and tick all rows of the page

Part of the M8 bundle #639. Builds on `262-choose-several-rows.md`, which left both out.

## Decisions

- **The mode travels with the links that stay on the list:** the pager, the sort headers, the quick choices of dates, the *Clear* link and the
  filter form (a hidden `select=1`). It is `TransactionViews.href(path, form, sort, page, choosing)`: `select=1` comes after the order and before the
  page, and is left out when not choosing, so every other address is unchanged. *Stop choosing rows* is the same list without it.
- **The ticks never travel.** They are per page by design (#262): a pager or sort link leads to a page with no box ticked.
- **Tick all is a link, not a script.** *Choose all rows on this page* is the same address plus `all=1`; the page then renders with every box that
  is not disabled ticked (a transfer between own accounts has a disabled box and stays unticked), and the link becomes *Untick all rows*, the address
  without `all`. It works without the script and in every browser; no header box is added, so there is nothing to keep in step with the script.
  `all` only counts while choosing, and a refused save keeps the ticks the owner had, never `all`.
- **After a save the page is left as #262 decided:** it goes back to the same list, not choosing, with the line that says how many rows were set. The
  mode is kept when the owner moves around the list, not when an action ends.
- No change to what is written: `CategoryService.setHandForRows` and the refusals are untouched.

## Assertions

No existing assertion was changed.
