# 260: categorise several rows of different counterparties at once

## What and why

A page of its own, `/review/several?page=N`, lists the rows of inbox page N (transfers between own accounts left out, as #147 does).
Nothing is ticked at first (counterparties are mixed, so "all" is rarely meant, the opposite of #147's one-counterparty group). One category is
set on the ticked rows as hand choices: no rule is made or offered. The write is `CategoryService.setHandForRows`.

## Decisions

- **A page, not checkboxes in the inbox.** The inbox rows hold several forms and the digit shortcuts of #403; forms cannot nest and
  everything must work without script. One page has one form, one select, one button. The link is next to *Accept all suggestions*.
- **Shared write.** The checks and the guarded `insert ... select` of `acceptSuggestions` moved into `setHandOnRows`; both public methods call
  it. Same all-or-nothing refusals (nothing ticked, too many, unknown row, transfer, unknown/archived/wrong-scope category), and a row that left
  the inbox since the page was shown is left alone and not counted (hard rule 10). The write is bound to the scope as it is at write time (#501).
- **One select, one `<optgroup>` per scope present on the page** (both-scope categories appear in each); the server checks every row's scope anyway.
- **Rows without a counterparty** can be ticked (#147's group could not reach them).
- **Refusals** show the page again with the ticks and category as posted; an unknown row uses `error.review.acceptAll.gone`.
- **Reuse for #418:** the history clean-up calls the same style of write with its own old-row where.

## Left out

Checkboxes directly on the inbox rows; several inbox pages at once; marking several rows "No category".
