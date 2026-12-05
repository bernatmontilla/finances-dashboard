# #373: the transactions filter applies on change

**Decision (owner, 2026-12-04, option 2).** `static/app.js` submits the filter form when a field of it
changes: a select, a date, a ticked account, an amount, and the search box when it is left (the
browser's `change` event). The buttons of the form are then not needed and the script hides them
(`hidden`, and `.filter-form button[hidden] { display: none }` because a button's own `display` wins
over the attribute). The page reloads.

**Kept.** `GuardTest` and hard rule 7: no `fetch(` in the script, no second render path. Without the
script the form and its two buttons work as before (a test reads the rendered form). The export form
is a separate form and is not touched.

**Details.** A text box (the search box, the amounts) sends at once on `change`, which the browser fires
when it is left or Enter is pressed; that comes before the Enter's own submit, so the script sends once
(a flag, free again after 1.5 s so an aborted load never blocks the form). A select (it changes at every
arrow key), a ticked account (several are ticked one after the other) and a date (some browsers change at
every digit of the year: `from=0002-01-01` was sent) wait until the changing stops: 500 ms, 800 ms for a
date. The control that was changed gets the focus back after the reload (its id, or name and value, in
`sessionStorage`; skipped when storage is not there). A text box does not, so tabbing out of it moves on.
Only a field with a `name` sends. Option 1 (fetch to the app's own address) stays open if a reload per
change is too slow on the small machine. Not done: a server-side limit on the year of `from` and `to`.
