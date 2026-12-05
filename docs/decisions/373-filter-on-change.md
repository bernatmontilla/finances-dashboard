# #373: the transactions filter applies on change

**Decision (owner, 2026-12-04, option 2).** `static/app.js` submits the filter form when a field of it
changes: a select, a date, a ticked account, an amount, and the search box when it is left (the
browser's `change` event). The buttons of the form are then not needed and the script hides them
(`hidden`, and `.filter-form button[hidden] { display: none }` because a button's own `display` wins
over the attribute). The page reloads.

**Kept.** `GuardTest` and hard rule 7: no `fetch(` in the script, no second render path. Without the
script the form and its two buttons work as before (a test reads the rendered form). The export form
is a separate form and is not touched.

**Details.** `change` of a text box comes before the Enter that submits it, so the script sends once
(a flag, cleared when a page comes back from the back/forward cache). Only a field with a `name`
sends. A `select` may send on every arrow key in some browsers; that is the cost of option 2 that the
owner accepted. Option 1 (fetch to the app's own address) stays open if a reload per change is too
slow on the small machine.
