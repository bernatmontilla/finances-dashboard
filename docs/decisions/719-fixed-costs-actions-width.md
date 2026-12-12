# 719: fixed costs Actions column, and room above a field that is jumped to

**Issue:** #719 (found by the `ui-checker` while checking bundle #713; the same on `main` before it).

## Decisions

- **Actions column.** The table of `/fixed-costs` from 64rem has fixed column widths. Actions was 16% (about 110 px at 1280 px),
  so an open *Missing* or *Price changed* panel stacked its buttons in it and the row grew to 460 to 500 px. The widths are now
  the spec's: name 22%, amount 14%, state 14%, date 20%, actions 30% (sum 100%). Amount and date keep the room their `nowrap`
  content needs; the room comes from name (30 to 22) and state (20 to 14), whose words may wrap to two lines
  (`overflow-wrap: anywhere` is already set on the cells). Actions stays at least 30% and above state; state stays at most 16%.
  A pixel minimum is not used: with `table-layout: fixed` a `min-width` on a cell is ignored, the percentage is what counts.
- **Go to the field (#651).** The link points to the id of the control, so the browser scrolled it flush to the top and its label
  was above the screen. `input, select, textarea { scroll-margin-top: calc(var(--tap) + var(--space-5)); }` (4.25rem: one
  tap-high label row plus a gap) leaves room for the label. It is on the controls and not on `.field` because `scroll-margin`
  applies to the element that is scrolled to, which is the control the link targets; a margin on the wrapper does nothing for
  `#<control-id>`. It is on every control, not only those in a `.field`, because the import-preview checkbox `confirmDuplicates`
  is not in one. Built from tokens, as the spacing and size guards want (#347, #511 to #513). CSS only, no script.
- `SpacingGuardTest` now also reads `scroll-margin-*`, so a literal step value there is found (it loosens nothing; `app.css` has none).
- Below 64rem nothing changes (the row is a small grid there).

## Tests

`RowLayoutPagesTest.theFixedCostsColumnsGiveActionsRoomForAnOpenPanel` reads `app.css`: actions at least 30 and above state,
state at most 16, amount 14, date 20, the five add up to 100. `FieldErrorsPagesTest.everyControlKeepsRoomAboveItWhenJumpedTo`
reads `app.css` for the scroll-margin rule. `SpacingGuardTest.aLiteralStepValueIsFoundAndNamed` has a `scroll-margin-top: 1rem` case.

## Measurements

Not measured in a browser in this round: the cloud session had JDK 21 only (the project needs 25), so neither the build nor
`scripts/dev/demo.sh` could run, and CI is the compiler. The earlier round measured open-panel rows of about 530 px at 26%
actions. The `ui-checker` run at 1280, 1024 and 360 px (light and dark, plus *Go to the field* at 360 and 1280 px) and the
row height at 30% are still to be recorded here by whoever has JDK 25.
