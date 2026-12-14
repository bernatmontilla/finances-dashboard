# 747: Reserved, Advances and Forecast in the Plan-page pattern

First slice of #747 (M11). Pattern: *A Plan page* in `docs/product/DESIGN.md`, as built for fixed costs in
`docs/decisions/727-plan-fixed-costs.md`. Where things are and how they look change; no figure, route, form
field, anchor id or domain rule does.

## What was decided

- **Reserved** (`/reservations`): the title with the one filled *Add a reservation* button, the tabs, then
  *N need a decision* (one decision card per open reservation whose payment was found), then one section per
  scope with a summary card (*Reserved so far* = the same total as before; the no-business-number notice sits
  inside the card), the open rows and the closed fold. The proposal block left the row, so nothing warns
  twice. A decision card posts the same `POST /reservations/{id}/close` form (same `transaction` and
  `usePaid` fields); *Other payments* goes to the close page. `ReservationViews.decisions` picks them
  (scope order, then row order).
- **Advances**: the headline block (reserved for *Today* by DESIGN) became a summary card holding the owed
  total, the people and the age line. Nothing on the page asks a decision, so it has no decision cards.
- **Forecast**: the lowest expected balance is a summary card: label, number (negative keeps its colour), the
  day with the link to the period, the warning words only when the page warns (edge unchanged), the lowest
  free to spend as a smaller line, and the age. The chart and everything below keep their order.
- **Details**: on all three pages the intro is behind one *Details* fold at the end; the `?` help is gone.
- **No page per reservation or per advance**: round 9 chose a page per fixed cost only. Filed: #753.
- **One summary card per scope on Reserved**: adding private and business would be a new figure.

## Left out (filed)

Budgets (#751), Income (#752, after #748), a page per reservation (#753).

## Tests that changed (hard rule 3)

Expectations follow the markup that moved; none was loosened to pass.

- `ReservationsPagesTest`: the proposal is now in the decision card above the rows, not in the row (the row
  must not contain it); the intro test checks the *Details* fold and the summary card instead of the `?` help
  and `scope-total`. The yearly test reads the decision card for its `usePaid` box.
- `AdvancesPagesTest`: the intro is in the *Details* fold, not `<details class="help">`; the total is a
  summary card.
- `ForecastPagesTest`: "Lowest expected balance: X on D" is now a label, a number and an *on D* line; the
  warning edge assertion checks the `warning` class of the card.
- New: `ReservationViewsTest` (decisions: none, no proposals, two scopes in order).

## Environment note

The cloud session had JDK 21 only; the build was run with `-Djava.version=21 -Dmaven.compiler.release=21`
for the touched and guard tests. CI builds with 25.
