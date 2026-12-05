# 445: values on hover for the review bars

- The bars of the monthly review (one per category) and the small month columns of the yearly review get an SVG
  `<title>`, the browser's own hover text: no script, no inline style, no new text outside `messages.properties`. The
  yearly review's big month chart keeps its readout from the one local script (#306); a native title is the simplest
  thing that gives the other two their values, and it works with the script off.
- A monthly bar says what the row says: *Spent X* and, with earlier months to compare with, the average. A yearly
  column says its month and what was spent in it (`MonthBarView` now carries both, formatted by the view as every
  amount is).
- The columns are `aria-hidden` and a title is a hover and long-press text, so the same lines are also written as a
  visually hidden list in the row's cell. That list is for a reader without a pointer; nothing is shown twice on
  screen. The monthly bars need no such list: the row's own text already holds the same figures.
- A page's `<head>` took the page title with `~{::title}`, which selects every `<title>` in the template, the
  ones inside an SVG too. These two pages now select `~{::head/title}`.
