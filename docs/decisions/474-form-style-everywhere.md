# 474: the form style on every other form

**Status:** done. **Issue:** #474 (part of bundle #632). Follows #316 (`316-settings-and-forms.md`).

## What it does

- Every visible control of every template is in a `div.field` with its label above it (`div.field-head`), as #316 built it. The old
  `<p><label>…</label><input></p>` wrappers are gone: account, balance, debt terms, reservation, reservation close, fixed cost, income
  source, goal, investment flow, the transaction page and its split and payback forms, budgets, the rule offer, import upload and
  preview, the review pages and the history clean-up.
- A hint beside a control moved behind the "?" of its field (`fragments :: help`). Text that changes what an action does and warnings
  stay visible (for example the hints beside the goal's pause, reached and reopen buttons).
- `FormStyleGuardTest` now reads **every** template (it lists the folder, so a new template is covered at once), not the twelve of #316.
- **A category picker inside a list row has no visible label**: it keeps its `aria-label` (an existing test asserts it) and sits in a
  `div.field`. The guard accepts a control with its own `aria-label` in a field as labelled; a bare control still fails. `.pick > .field`
  in `app.css` keeps such a picker in its line.
- One form has one primary button: the confirmation inside the scope warning of the account form is now a secondary button, the save
  button is the primary one.

## Left out

- **Field errors next to the field and linked from the top box (#316's second part) for these forms.** That needs each controller to
  say which field a refusal belongs to (`FieldErrors`, `errorField`), a Java change per form with its own tests. The top box with the
  unchanged text stays. Filed as a new issue without labels. Reservation close already had it and keeps it.
- Screenshots at 360 and 1440 px: see the PR description (the `ui-checker`).
