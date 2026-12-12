# #658: no "What this estimate assumed" without an estimate

- `forecast.html` renders the section only when the page shows an estimate (`page.shown()`). With no private current account, or a sum
  that does not fit, the page says why it is not shown and nothing more: a heading over a fold that explains an estimate that is not there
  only suggests there is one.
- Spec change to an existing assertion (hard rule 3): `ForecastPagesTest` used to require the heading on the page without a private
  current account; it now requires its absence, and the same for the too-large case.
- `ForecastWarningSettingsPagesTest` read the threshold sentence from the assumptions section of a page without an estimate; the test now
  gives the installation a private current account with a balance, so there is an estimate and the assertion itself is unchanged.
- Not changed: `/runway` has the same pattern (its test still requires the heading beside "you have no private savings account in use").
  The issue is about the forecast; the runway page is left as it is and filed apart.
