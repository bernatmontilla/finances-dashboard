# 108: row layout for the list pages

Builds on the design pass of #78 (`78-design-pass.md`). Markup and CSS only: no calculation, route, form field or message text changed.

## The pattern

A list that gets the layout has `rows` on its `<ul>` (`class="list rows"`). Each `<li>` has these children, in this order:

- `.row-name`: the name, a link where it is one. Weight 600, column 1.
- `.row-amount`: the figure and what dates or qualifies it (age phrase, type note, stale mark, rhythm), column 2 of the same line.
  The figure never wraps; the lines under it are 0.875rem and may.
- `.row-detail`: secondary lines, full width, 0.875rem, `var(--muted)`. Marks inside (`.pending`, `strong`) keep the normal text colour.
- then whatever spans the row: `.actions`, `.notice` flags, `<details>`, forms.

`ul.rows > li` is a two-column grid, `minmax(0, 1fr) fit-content(50%)`, so the name keeps at least half the row. The child combinator keeps
nested lists (the charges of a proposal) out of it. The `<li>` gets no class (tests match a bare `<li>`); the new class goes on a wrapping
`<span>`, never on the name link.

## Where it applies

Accounts (page and overview), open and closed reservations (page and overview), fixed costs (running, paused, ended, the overview's "still to
come"), proposals, rejections. The transactions list keeps its own grid (`list transactions`, asserted by a test): the counterparty comes first
and the date line moved into `.who`; the review inbox keeps its own markup and order.

## Choices

- An open reservation shows its full amount on the right; "Reserved X of Y" is in the detail. The full amount is what the owner typed and what
  closed rows show.
- The rhythm of a fixed cost is its own small line under the figure (`.rhythm`), so "every half year" cannot crowd the name at 360 px.
  `fixedcosts.amountEvery` is no longer used by the fixed-costs page; `income.html` still uses it.
- The age and the stale mark of an account balance sit under the figure, not in the detail (hard rule 9).
- The `reservationDue` fragment is now a `th:block` taking `(row, withSchedule)`; the reservations page passes `true` to add the amount to set
  aside per month. The close page wraps it in `p.reservation-due`.
- The status of a fixed cost lost the class `balance`; it is `fc-status`.
- Not done, left to #186: income, review, categories, rules, build-up and balance history. Clipping long text is #109.
