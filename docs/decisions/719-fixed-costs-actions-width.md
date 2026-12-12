# 719: fixed costs Actions column, and room above a field that is jumped to

**Issue:** #719 (found by the `ui-checker` while checking bundle #713; the same on `main` before it).

## Decisions

- **Actions column.** The table of `/fixed-costs` from 64rem has fixed column widths. Actions was 16% (about 110 px at 1280 px),
  so an open *Missing* or *Price changed* panel stacked its buttons in it and the row grew to 460 to 500 px. The widths are now
  name 26%, amount 12%, state 18%, date 16%, actions 28% (sum 100%). Name, amount and date keep room for their usual content
  (`overflow-wrap: anywhere` is already set on the cells); the state column is the one that gave most.
  A pixel minimum is not used: with `table-layout: fixed` a `min-width` on a cell is ignored, the percentage is what counts.
- **Go to the field (#651).** The link points to the id of the input, so the browser scrolled the input flush to the top and its label
  was above the screen. `scroll-margin-top: 4rem` on `.field input, .field select, .field textarea` leaves room for the label (and a
  help line of one row). CSS only, no script.
- Below 64rem nothing changes (the row is a small grid there).

## Tests

`RowLayoutPagesTest.theFixedCostsActionsColumnIsWideEnoughForAnOpenPanelAndAFieldClearsTheTopWhenJumpedTo` reads `app.css`: the
actions width is at least 26%, the five widths add up to 100%, and the scroll margin rule exists. The look itself is checked in a
browser (`ui-checker`).

## Not built locally

The environment had JDK 21 only (the project needs 25), so the build ran in CI.
