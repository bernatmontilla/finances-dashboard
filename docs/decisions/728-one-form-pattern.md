# 728: every form and confirm page in one pattern (M11)

Issue #728 (`docs/product/DESIGN.md`, *A form*; picture `docs/product/design/form.html`). Only templates, `app.css`,
`messages.properties` and tests change: no route, model attribute, field name, value, default or validation rule.

## The pattern

- **Page**: `a.back-link` (fragment `backLink(href)`, to where *Cancel* goes), the one `h1`, one `form.card` in `main.narrow`.
  The target of back link and *Cancel* is one `th:with="cancelTo=..."` on `main` (not `back`: `TransactionsController` has a
  model attribute of that name).
- **Field**: `div.field` with the `label`, the control, a `p.field-hint` (id `<field>-hint`, text from the old `*Hint` key) and
  `fieldError`. The control names the hint and, when it is refused, the error in `aria-describedby`
  (`'x-hint x-error' : 'x-hint'`). The `?` fragments `help`/`helpWith` are gone from every form; they stay for the report and
  list pages outside forms (other M11 rows) and in Settings (#730).
- **Choices**: fragment `choices(name, legendKey, codes, current, prefix, hintKey)`: radio boxes, same `name` and values as the
  select had; the checked one is the one equal to the model value, the first when none matches (what a select sent). An empty
  code is *Any*. Done for scope (account, fixed cost, reservation, own IBAN, rule), kind (account, income), source (account),
  direction (investment flow, rule). Stay selects: lists of the owner's data (accounts, categories, banks) and the rhythm (five
  values), and the category scope of *Add a category* (its empty choice reads *Both scopes*, not *Any*).
- **Details**: one `details.details` per form, `th:open` when a field in it has a value or is named by `errorField`.
  Which optional fields fold:

  | Form | Folded (summary) |
  |---|---|
  | fixed cost | paid to, IBAN, leaves from, category (*Recognise the payment automatically (optional)*) |
  | income source | payer, IBAN (*Recognise its payments automatically (optional)*) |
  | goal | date, share (*More about this goal (optional)*) |
  | rule | IBAN, bookkeeping hint, account, scope, direction (*Narrow it down (optional)*) |
  | split, import upload, rules apply, reservation close and link | the long explanation (*Details*) |

  A required field never folds. The page-level `?` of a form page became one `p.purpose` sentence where the page had one and
  a *Details* fold under the title where its text is longer.
- **Buttons**: *Save* is `button.filled`; *Cancel* is a quiet `a.button`; other answers `.outlined` (`.secondary` is renamed
  where a page was touched). A destructive answer, on a confirm page or *Remove* on an edit form, is `button.destructive`.
  No confirm step was added anywhere.
- **Confirm pages**: back link, title, the consequence (the existing `purpose`, `intro` or warning, no text merged because none
  said the same thing twice), the facts, then the two answers. Restore keeps its typed word and its separate cancel POST.

## Guard

`FormStyleGuardTest` keeps what it checked and adds: no `help`/`helpWith` inside a form; a `p.field-hint` has an id that a
control (or the choices `fieldset`) of its field names in `aria-describedby`; no filled `button.danger` (the `link danger`
text button of a list row stays); `.outlined` and `.destructive` are not primary buttons. `settings.html` is exempt from the
first and third rule (`EXEMPT_UNTIL_730`); #730 removes it.

## Tests changed on purpose (hard rule 3)

- `FieldErrorsPagesTest.assertNamesField`: the control is described by the error *and* its hint (`aria-describedby="x-hint x-error"`).
- `FixedCostsPagesTest.theTransferBoxIsStoredOnlyWhenSentAndAnEditWithoutItClearsIt`: the page now has a checked scope radio, so
  it checks that the *transfer* box is not checked instead of that nothing is.

## Left out

Field errors next to the field for forms whose controller names no field: #764.

Also changed to follow the new markup (same behaviour checked): `AccountsPagesTest` (a flow's direction and the account's scope are
radio boxes, the clear-choices button is `destructive`), `FixedCostsPagesTest` (the rule form's scope and direction are `checked`
radios), `FormStylePagesTest` (the rule form's hints are `p.field-hint`, the control is described by hint and error),
`IncomePagesTest` (the kind is a `checked` radio), `ReservationsPagesTest` (the close page's intro is a *Details* fold),
`TransactionsPagesTest` (the split form's class), `FieldErrorsPagesTest` (a refused choice names its `fieldset`).
