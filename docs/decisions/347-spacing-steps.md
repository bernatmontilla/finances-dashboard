# 347: spacing in app.css on the --space-* steps

Finishes what #302 started. No page changes: each literal was swapped for the step of exactly the same size, so the computed
styles are identical. The diff in `app.css` only replaces values with `var(--space-N)` or `calc(-1 * var(--space-N))`; no selector,
token value or `--radius` changed.

## The rule

Inside a spacing property (`margin*`, `padding*`, `gap`, `row-gap`, `column-gap`, `inset`, `top`, `right`, `bottom`, `left`,
`scroll-padding*`) a value of 0.25, 0.5, 0.75, 1, 1.5 or 2 rem is written as `--space-1` … `--space-6`, also inside a shorthand.
A negative value is `calc(-1 * var(--space-N))`. `SpacingGuardTest` reads `app.css` and fails on a literal step value, naming the
line and the value. The token block passes by itself: the steps are custom properties, not spacing properties.

## Not spacing, untouched

`font-size`, `line-height`, `width`, `min-width`, `max-width`, `height`, `min-height` (the 2.75rem tap target), `border-radius`,
media-query widths, `grid-template-columns` tracks, and every `px` value (borders, SVG insets).

## Off-step values that stay literal

Rounding them would change the layout, so they stay as written. Whether they become steps is a design choice for a later restyle (#511).

| Value | Where | Why it stays |
|---|---|---|
| 0.125rem | badge padding (3 places) | hairline gap, between no steps |
| 0.3125rem | bottom of a phone menu entry | with the 0.625rem paddings it keeps entries at the 2.75rem tap height |
| 0.375rem | 11 paddings and margins | between `--space-2` and `--space-3` |
| 0.625rem | 9 paddings, mostly list rows | keeps link rows at the 2.75rem tap height |
| 1.25rem | 2 indents | between `--space-4` and `--space-5` |
| 5.5rem | `scroll-padding-bottom` and the bottom padding under the phone menu | the height of the bar (#513) |
| 15rem | `body { padding-left }` | the width of the sidebar menu (#513) |
