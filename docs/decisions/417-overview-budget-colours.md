# 417: the overview budget bars are in category colours

Issue #417, after #312. The bars on the overview Budgets card are drawn in the colour of their category (`CategoryColour`, by the
category's id), the same as on the Budgets page, so a category looks the same everywhere.

**This replaces the bar-colour part of decision 307**, which painted a near bar amber and an over bar red. Decision 307 itself is not
edited. What stays from 307: an over budget is still a full bar plus the word, and the near or over state is told by the words
"Near the limit" / "Over the limit" and the percent text, so colour is never alone. The words keep their amber and red.

- The category class goes on the `<li>` (with `near`/`over`), not on the `<svg>`, so the `class="budget-bar"` assertion of
  `OverviewPagesTest` is unchanged. `.budget-rows .budget-bar .fill` uses `fill: var(--cat)`; the two rules that filled near and over
  with `--attention`/`--over` are removed.
- The class comes from `RowView.colourClass`, added by #312; no new token and no colour outside the token blocks.
- An archived category with a budget keeps its id's colour (the colour never depends on the archived state).
- Left out: the committed segment on these bars.
