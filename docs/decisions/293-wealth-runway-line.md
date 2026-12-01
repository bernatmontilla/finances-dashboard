# 293: The runway line on the wealth page

The wealth page shows the same private runway line as the overview ("Runway: 8.1 months (estimate)", linking to `/runway`), in its own
`div#wealth-runway` between net worth and the history. It is shown only when a private savings account is in use, like on the overview.

- The figure is `runway.estimate(false)`, the same call as the overview: private only, no history queries. The savings-and-investments
  variant and business runway (#292) are not shown here.
- One source for both lines: `RunwayViews.line(...)` builds the view (null without private savings) and `fragments :: runwayLine` holds the
  markup (the link, the stale mark and `runwayAge`: oldest balance, stale accounts, spending basis, gaps). The overview uses them too, so
  the two cannot drift apart. No new message key.
- The line changes no figure on the page; a GET of `/wealth` still stores nothing.
- No navigation entry for `/runway` (decision 127 stays).
- Not done here: runway with investments on the wealth page (#340), a navigation entry (#341).
