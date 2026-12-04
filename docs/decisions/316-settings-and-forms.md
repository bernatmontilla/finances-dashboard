# 316: settings pages and forms in the new style

**Status:** done for the Settings group. **Issue:** #316 (first slice). The form style on every other form is #474; the
review inbox, build-up and import lists are #475.

## What it does

- Every page of the group, and every section of `/settings`, starts with one line on what it is for
  (`p.purpose`, key `<area>.purpose`). The old intro text is unchanged and sits behind a "?" (`details.help`).
- One form style: `div.field` holds `div.field-head` (the `label for` and, when there is help, the "?"), the control and
  `fieldError(id)`. A hint beside a control moved behind the "?" of its field. Text that changes what an action does, and
  warnings, stay visible (`backup.secrets`, `backup.restore.intro`, `notifications.labels.note`, `bank.link.terms` ...).
- A refusal is shown twice: the box on top (`error`, `role="alert"`, unchanged text) with a link *Go to the field*, and
  the same words beside the field with a sign (no `role`, so it is not read out twice). The field gets
  `aria-invalid="true"` and `aria-describedby="<id>-error"`.
- Widths are CSS only (`.field ...` in `app.css`); a field never gets wider than its column.
- Categories: each row has its colour dot (`CategoryColour`, #302) and one `details.category-menu` that holds rename,
  archive, merge and delete. Rules: the category of *sets X* has its dot; up, down, edit and delete stay visible.
- `/settings`: bank runs, after-tax fetches, private-expenses fetches and notifications sent are folded behind a
  `details` whose summary carries the count (`settings.history.show`). An empty history shows its "none yet" line and
  has no fold. Nothing that is a current state (the after-tax value with its age, consent ended with *Renew*, the
  held-back warning and its button, the last fetch result) is folded.

## Decisions

- **Which field.** `FieldErrors.field(key)` is a pure map from a message key to a field id. The controller only asks for
  the form that was posted, so a key two forms can raise (a name already taken) marks the add form's `name` and never
  a rename. Refusals of the form as a whole (`error.rule.no_match_field`, `.too_broad`, `.not_matching_source`,
  `error.category.in_use` ...) belong to no field. `backup.error.not_confirmed` is also not in the map: the restore page
  names `confirm` and the undo form `undo-confirm`, because the same key comes from both.
- **Status codes are unchanged.** The rule, category and own-IBAN forms answer 200 with the page and the refusal, as
  before (their tests say so); the restore and undo refusals keep their 400/503. The spec said 400 for the rule
  form: that does not match the code, and changing it would change existing assertions for no gain, so it stays 200.
- **No check-digit check on own IBANs.** The spec expected an IBAN with wrong check digits to be refused; the
  validator (`OwnIbanService`) only checks the shape, and the fictional set is not check-digit valid anyway. The test
  uses text that is no IBAN at all.
- **The inbox start and notification field errors** keep their ids, `role="alert"` and autofocus; they got the shared
  classes (`field-error` with the sign for the notification fields) and the inbox start got `aria-invalid`.
- **New anchor** `#add-category` on the categories page (the section of the add form). No anchor, route, method or
  field name was removed or renamed.
- **Guard.** `FormStyleGuardTest` reads the templates of the group: every visible control is in a `div.field` after a label
  for it, no `span.muted` in a field, at most one primary button per form. It also shows that it refuses a bad sample.
  Widening it to all templates is part of #474.

## Assertions

No existing assertion was changed or removed. New assertions were added to `SettingsBackupPagesTest` (the field links of
the restore, undo and upload refusals), and `FormStylePagesTest`, `FieldErrorsTest` and `FormStyleGuardTest` are new.
