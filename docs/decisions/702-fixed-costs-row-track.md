# #702: the fixed costs row keeps its name column at 360 px

- `.fixed-costs-table tr` (the small-screen grid) had `minmax(0, 1fr) auto`. The date cell has `overflow-wrap: anywhere`, so the `auto`
  track took its whole max-content width (a long "paid by a transaction booked …" line) and the `1fr` track got about 2 px.
- The second track is now `fit-content(50%)`, the same as `ul.rows > li`: it takes its content up to half the row, the name column keeps
  the rest (at least half). The long line wraps inside its half.
- Checked at 360 px and 1280 px, light and dark, on the demo: the Telecom row (paid by a transaction) has a name column of 150 px and is
  293 px tall instead of about 1,400 px; no horizontal scroll.
- Test: `RowLayoutPagesTest` reads the stylesheet (a browser layout cannot be asserted in the build).
