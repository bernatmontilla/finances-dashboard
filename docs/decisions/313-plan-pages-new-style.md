# 313: reservations, fixed costs and income in the new style

The Reservations, Fixed costs and Income pages follow *Look and use*: number first, details on tap, colour never alone. No figure changes,
no route, form field, stored row, migration, dependency or script. Plan pages part 2 (part 1 was #312).

- **Percent in the domain**: `ReservationStanding.percent()` and `IncomeMonth.SourceMonth.percent()` use `Saving.percent` (whole percent,
  truncated). Income has none when nothing (or zero) is expected. The view rows only clamp it for the bar (`bar()`, 0 to 100), so more than
  expected shows a full bar and the existing *above* sentence, never a longer one. `SourceRow.percent` is an `Integer` so "no bar" and "an empty
  bar" (a negative received amount) stay apart.
- **Bar**: an `aria-hidden` inline `<svg class="progress-bar reserved|received">` (own class, so the budget rules do not apply). Fill: slate
  `--planned` for reserved, green `--in` for received. The words (*Reserved X of Y*, *expected / received* and the difference sentence) always sit beside it.
- **Reservations**: open ones stay a card list; edit, *Close against a payment* and *Close* are in a per-row `<details class="details reservation-menu">`;
  closed ones are in one `<details>` per scope with their count. The intro and the hint (with its link) are behind a `?`. The total reserved per scope
  leads, large (`.scope-total`).
- **Fixed costs**: the running ones are a table per scope in the #308 pattern (`.fixed-costs-table`: a grid per row below 64rem, a real table from it,
  explicit roles). Columns: name (counterparty, account, category under it), amount and rhythm, state, date, row menu. Paused and ended ones stay
  `<li>` lists (`list fixed-costs rows`, `list fixed-costs closed rows`) in their own `<details>`. Proposals moved to `<details id="proposals">` after the
  scopes, with their count. The `fixedCost(row)` fragment is now only the paused and ended `<li>`; the table row is `fixedCostRow(row)`; the word is
  `fixedCostWord(row)` and the actions are `fixedCostMenu(row)`, shared.
- **One state word**, decided in `FixedCostViews.Row` (`wordCode()`): *Missing* if a missing flag is open, else *Price changed* if a price flag is open, else
  the status. Both flags open: *Missing* (the more urgent question; the menu still holds both). A sign per word (`fixedcosts.sign.*`, `aria-hidden`) and a
  class: paid green, still to come slate, missing and price changed amber (`--attention`: needs a look; red stays for over and stale), the rest muted.
  The *Overdue* word stays beside the state. The row menu is open when the row has a flag, so a question is never hidden.
- **Income**: order is month navigation, totals (*Expected* and *Received from your sources* large, *Other income* and *All income* smaller), the age line
  (inside `#totals`, never folded), then the sources. Per source: name, the bar when something is expected, the words, and a per-row `<details>` with the
  expected-amount form, the received transactions with their unlink and decide forms, and *Edit*. It opens when a refused expected amount comes back
  (the error is a page-level one, so every irregular source's menu opens). `#other-income` is a `<details>` with its count and total; the link and decide forms
  are unchanged inside it. The intro and the other-income note are behind a `?`.
- **Every route, method, field name and anchor id is kept** (`reservation-N`, `fixed-cost-N`, `income-source-N`, `scope-*`, `proposals`, `rejections`,
  `sources`, `totals`, `other-income`).
- **Assertions changed (hard rule 3, the spec changes this markup)**, all in `RowLayoutPagesTest`:
  - `aFixedCostRowHasItsAmountWithTheRhythmUnderItAndTheStatusBelow`: a running fixed cost is a table row (`col-name`, `col-amount`, `col-state`,
    `col-date`, `col-actions`) instead of an `<li>` with `row-name`, `row-amount`, `row-detail`; the page contains `fixed-costs-table` instead of
    `list fixed-costs rows`. The same amounts, rhythm, state and date are asserted. The overview's glance rows are unchanged.
  - `aProposalAndARejectionHaveTheSameShapeAndKeepTheirActions`: the proposals are no longer in a `<section>`, so the row is cut at the footer instead of
    at `</section>`. Nothing asserted about the row changed.
  - `idOf`: also finds the id on a table row. The helper `cell` also stops at the next `col-*` cell.
  - `pausedAndEndedFixedCostsHaveTheSameShape` and its `list fixed-costs closed rows` assertion are unchanged.
- **Left out**: the overview's blocks and the close page (#429), income proposals (#430), sorting the fixed-costs table (#431), the Advances page (#432).
- No `style=`, no inline script, nothing from another host. Every text is in `messages.properties`.
