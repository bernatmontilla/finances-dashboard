# #431 Sort the fixed-costs table by a column

Part of the M7 bundle #548. Left out of #313; the pattern is #397 (transactions table).

- `/fixed-costs?sort=<name|amount|date>&order=<asc|desc>`; anything else is no sort and no error
  (an order cannot make a figure wrong). `FixedCostSort` (web package, pure) holds the order and
  turns a list of `FixedCostMonth` into the sorted list; the views and the template only show it.
  No sort keeps the order the page always had.
- **Amount** sorts by what a cost comes to in a year (one charge times `Rhythm.perYear()`), so a
  yearly and a monthly cost compare; the amount shown stays the one of one charge. **Date** is this
  month's charge, else the next one; a cost with neither comes last whichever way. **Name** is
  without case. Every order ends with the name and the id, so it is total. The state column has no
  sort: it is a word, not an order.
- The choices are a *Sort by* line above each table (visible at phone width too, where the header
  row is hidden), and the headers carry `aria-sort`. The links end with `#scope-<slug>`, so the
  block stays in view. The same sort applies to every scope's table; the paused and ended lists,
  and the costs from the bookkeeping tool, keep their order. A page that shows a refused form
  again uses no sort.
