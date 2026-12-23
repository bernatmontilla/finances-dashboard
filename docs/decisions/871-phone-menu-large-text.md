# 871: the phone menu at large text

Date: 2026-12-23. Part of issue #871; replaces the scrolling bar of #846.

At 200% text on a phone the five entries of the bottom bar need more than the width of the screen. The bar scrolled inside
itself, so *More*, the only way to Wealth, Reports and Settings, was off the screen with nothing that said so.

**Decision: a second row.** The entries that do not fit go under the others. The order stays the same, and nothing is hidden,
shortened or replaced by an icon.

- The list is a wrapping flex row, so it also works where only the letters grow and no query sees it.
- Below 15.25rem of width (large text, or a zoomed page) a row is 44 px high whatever the text size, and the count goes beside
  *To do*. Two rows then take about 89 px, as much as the one row at 200% did.
- `flex-basis: 22%` there keeps *More* from standing alone on the second row.

Not chosen: smaller letters in the bar (the owner asked for large text), icons only (a new thing to learn, and they need names
anyway), a bar that is not fixed (the menu would be far away on a long page).

Still open in #871: long words that break, a cut `select`, chip strips with the active chip off the screen, a minus sign at the
end of a line.
