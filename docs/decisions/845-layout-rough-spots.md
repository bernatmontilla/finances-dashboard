# 845: five rough layout spots on Today, fixed costs, transactions and history clean-up

Found in the hand walk of #839. Only where things sit and how they wrap changes; no figure, URL, id or message text.

- **Accounts card on Today.** The row was a grid `minmax(0, 1fr) auto`; the `auto` column took the width of the amount and its age first, and the card's
  `overflow-wrap: anywhere` then broke the name inside words. The row now wraps (`flex-wrap`): the name has a basis of 12rem, so when the amount and age
  would squeeze it they go under it. The name uses `overflow-wrap: break-word`: it breaks at spaces, and only a single word wider than the card is split.
  This also fixes the narrow three-column layout from 80rem without a new breakpoint.
- **Empty side panel.** `HeadlineViews.Block.hasSide()` is true when any of the three small figures shows (still to come, net worth, runway: the same
  conditions as the `.mini` children). The panel is not rendered otherwise, so no empty `role="group"` is left.
- **Budgets card.** With no budget this month it says `budgets.none` (existing message), muted, like its neighbours. Id `budgets-none`.
- **Fixed-cost rows below 30rem.** Grid placement only: tile on the left over both lines, name and muted line on line one, amount and *every month* on line
  two under the name, arrow on the right. The DOM order is unchanged. Only a row that has `.date-row-amount` (the fixed-costs lists) is affected, not
  the date rows on Today. 30rem: from about there the four columns fit a name of two words.
- **Transactions below 43.75rem.** `.who-sub` wraps and the `.only-phone` span (date and account) is no longer cut: it takes its own line when needed and wraps at
  spaces. The description stays cut to one line with its `title` (decision 726).
- **History clean-up.** The checkbox label sat on its own line because `label:has(> input[type="checkbox"])` and `label` beat `.group-tick`. The rule is now
  `.history-groups .who .group-tick`, and `.who` is a flex row (box, name, scope chip). From 64rem every control has an explicit grid cell
  (pick column 4, *Leave* 5, rows link 6, all on row 1), and the suggestion, when there is one, has its own full-width row 2, so groups with and without
  a suggestion line up.

## Test changes

`OverviewPagesTest.theSectionsComeInOrder...` asserted `headlineSide(page)` on the empty installation; that helper needs the panel, which is now not
rendered. The line asserts instead that the page has no `headline-side` (the spec changes that behaviour). No other assertion was changed.

Not checked here: the demo at 360 px and 1280 px by eye, see the PR description.
