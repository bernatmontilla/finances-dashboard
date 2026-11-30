# #78 Design pass: one layout, readable amounts, short ages

The style rules later page issues follow. Plain CSS in `static/app.css`, no script, no font or image from another host.

## Layout

- Every page takes `pageHead(title)`, `nav(current)` and `footer` from `fragments.html`; a guard test names a template that does not. A page
  passes its title as `~{::title}`. `current` is `overview`, `accounts`, `transactions`, `reservations`, `fixedCosts`, `settings` or `null`
  (the error page). Detail pages mark the section they belong to (build-up: overview; import pages and the balance form: accounts; and so on).
- The navigation is plain links. The current one has `aria-current="page"`, a thick rule under it and a boxed background, so it does not rest on colour; the weight stays equal, because a bolder word breaks its label in a grid cell at 360 px.
  At 360 px the six links sit in a grid of three: usable, no horizontal scroll, no JavaScript. A guard test keeps `<script` out of templates.
- The footer shows "Version x" from `LayoutAdvice`, a `@ControllerAdvice` that puts `version` in every model, the error page included.
  `OverviewController` no longer sets it.
- Page width is `44rem`, with `1rem` padding (`0.75rem` at phone width).

## Overview order

Headline cards, then what needs attention (sync result, stale figures, expiring consents, fixed-cost flags), fixed costs still to come,
reservations, then the accounts. *Sync now* and its hint sit under the "Accounts" heading, next to the figures it refreshes. The page has no
"Overview" heading any more; the navigation marks it.

## Amounts and ages

- `.amount` has tabular figures. An incoming transaction (`TransactionViews.Row.incoming`, decided in Java: above zero) gets the class
  `incoming`, a green figure and a rule at the row's edge. The figure text is unchanged: outgoing keeps its minus, incoming gets no plus.
- A negative headline has a heavier red border and the "Below zero" line starts with a warning sign: the sign of the amount stays.
- The age of a balance or headline is one phrase, the existing `age.*` text with its parentheses, as the summary of `<details class="age">`.
  "as of {date}", "Oldest part:" and the note "fetched …, the bank gave no age" are inside; the `title` carries the date for hover.
  The note "type X, not the booked balance" stays beside the amount: it changes what the amount means, so it is not hidden (hard rule 9).
  An age the bank did not give (the fetch time) shows a star after the phrase and the note in the hover title. A small triangle marks the phrase as tappable.
  `BalanceView.hasAgeNote()` and `hasTypeNote()` tell the two notes apart.
- The "Transactions delivered {date}" line is not changed here (#110).

## Buttons and messages

Four kinds, by class: default (primary, filled blue), `secondary` (outlined), `link` (text) and `danger` (filled red). `.error`, `.notice`
and `.notice.warning` share one box; error and warning differ by border and weight, and still carry their text.

## Left out

Row layout of the lists (#108), clipping long text (#109), the age phrase of "Transactions delivered" (#110), a dev command with a fictional
data folder for screenshots (#111).

## Compatibility

No route, link target, form field, message text or migration changed. Existing assertions are unchanged. Two new message keys
(`nav.label`, `overview.accounts`).
