# #704: no "What this estimate assumed" on /runway without an estimate

- Same as #658 on the forecast (`docs/decisions/658-forecast-no-empty-assumptions.md`). `runway.html` renders the fold only when at
  least one runway figure is shown: the private savings figure, the one with investments, or the business figure. With no private
  savings account, or only figures that are not shown (no balance, no history, no spending, too large), the page says why and nothing
  more.
- Spec change to existing assertions (hard rule 3): `RunwayPagesTest` used to require the heading on the page without a private
  savings account; it now requires its absence, and the same for the two cases where the figure is hidden with its reason.
- Not changed: the wording of the assumptions, and the page when any figure is shown.
