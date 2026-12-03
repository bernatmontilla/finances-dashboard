# #306: the local script, first use: chart values on hover and focus

Follows `arch-local-script.md`. The app serves one script, `static/app.js`, loaded from `fragments :: pageHead` with
`<script src="/app.js" defer>`; the error page uses the same head, so it has the tag too.

## What the script does

- **Line charts** (`fragments :: lineChart`): the server renders a *Details* table under each chart (a `<details class="details">` fold) with one row for
  every change of the value and for the first day of every break (`LineChart.points`). Each row carries `data-x` (the day, in the unit of the path data)
  and `data-label` (the whole sentence, from `messages.properties`). The script only picks the row that stands on the pointer's day (the last row that has
  started: it is a step line) and sets the text of an empty `aria-live="polite"` paragraph to that row's `data-label`. No arithmetic on amounts, no text of
  its own. A break row reads "no current balance", never zero.
- **Yearly bars**: each `<svg class="bars">` has a `data-label` (month, in, out). One hidden readout in `#months` is moved into the row under the pointer or
  focus and filled from it. It is `aria-hidden` because the same figures are already text in that row.
- Without the script nothing is lost: the Details table has the same values, and the rows of the yearly review show their amounts.

## Why focus sits on the `<figure>`

The SVG is `aria-hidden` (its figures are in the caption), and a focusable element inside hidden content fails WCAG. The script sets `tabindex="0"` on the
figure itself, so without the script nothing is focusable that does nothing. On focus it shows the newest row; arrows move one row, Home and End jump,
Escape hides the readout.

## The guard (`GuardTest`)

- `fragments.html` holds `<script` exactly once, and that is the tag `<script th:src="@{/app.js}" defer></script>`. Every other template holds none.
- No `on…=` attribute (`onclick`, `th:onclick`) and no `javascript:` anywhere in a template; HTML comments are not looked at.
- `app.js` holds none of `fetch(`, `XMLHttpRequest`, `WebSocket`, `EventSource`, `sendBeacon`, `import(`, `eval(`, `new Function` (hard rule 7).
- The literal-attribute check also covers `data-label`.
- The page tests that asserted `doesNotContain("<script")` now use `PageAssertions.ONLY_THE_APP_SCRIPT`: exactly one `<script src="/app.js" defer></script>`,
  no `on…=`, no `javascript:`. This is the spec-driven change of an existing assertion (hard rule 3): inline script stays forbidden on every page.

## Content-Security-Policy

`ContentSecurityPolicyFilter` (highest precedence, so the 403 of `SameOriginFilter` carries it too) sets `Content-Security-Policy: script-src 'self'` on
every response. Other directives are left out on purpose (#371).

A break row keeps the amount put in as a column of the table, but its `data-label` ("no current balance") does not repeat it.

## Size

A balance chart over two years of daily changes has up to about 730 rows. They sit in a closed fold, so the first view stays light; shortening the table
for long histories is #374.

## Left out

A cursor line on the chart (#370), more CSP directives (#371), inbox shortcuts (#372), a filter without reload (#373), a shorter table (#374).
