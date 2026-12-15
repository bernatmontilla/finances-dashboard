# 752: Income page in the Plan-page pattern

The income page follows *A Plan page* (`docs/product/DESIGN.md`), as Fixed costs (#727), Reserved (#747) and Budgets (#751) do. Only places and looks change: no figure, route, form field or anchor.

- **Page head**: the one filled button, *Add an income source*, sits beside the title (`page-head`); the old `<p class="actions">` link is gone.
- **Summary card**: `#totals` is a `card summary-card`. *Received from your sources* is the key number, with *of €X expected* under it, then *Other income* and *All income*, then the age line (`incomeBasis`). Every value is the string the view already made; nothing is added in the template (hard rule 8). Age and stale mark stay inside the card (hard rule 9).
- **Rows**: the sources use the Reserved row layout (`rows`, `row-name`, `row-amount`, `row-detail`) with the same bar, messages and conditions. The *Details and changes* menu stays on the list with all its forms; a page per income source is a separate owner choice (#806), as for reservations (#753) and budgets (#801).
- **One Details fold** at the end (also on the invalid-month page) replaces the `?` help; the intro and the other-income note each appear once.
- **No decision cards**: proposals stay a count line to `/income/proposals` (#748).
- **Tests changed on purpose** (hard rule 3): `theIntroIsBehindAHelp…` checked the `<details class="help">` and the `<dt class="main">Expected</dt>` figure; it is now `theIntroIsBehindDetails…` and checks the Details fold, the card, the single filled button and the order. None is loosened. A new test covers the invalid month.
