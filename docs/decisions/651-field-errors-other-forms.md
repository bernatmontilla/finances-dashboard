# 651: field errors next to the field on the other forms

**Status:** done for all forms except the transaction split and payback (see below; done in #708, `708-field-errors-split-payback.md`). **Issue:** #651, part of bundle #693.
The pattern is the one of #316 (Settings group) and the reservation close form.

## What it does

A refusal of these forms is shown as before in the box on top, which now links to the field (*Go to the field*), and again
beside the field with a sign; the field gets `aria-invalid="true"` and `aria-describedby="<id>-error"`. Status codes, message
texts, field names, routes and anchors are unchanged.

Forms: account (add, edit), balance (add, edit), investment flow (add, edit), debt terms (add, edit) and lender, reservation
(add, edit, set reserved), fixed cost, income source, goal (add, edit), budgets (the add form and the change form of each row),
the rule offer of the review inbox, import preview (the box to tick) and import upload (no file, too large).

## Decisions

- **Which field.** `FieldErrors.field(form, key)`: per form, a short list of message-key starts in order, the first that matches
  names the id of the input. A key not listed is a refusal of the whole form (an archived account, a missing record) and names no
  field. The controller asks only for the form that was posted, so a key that two forms can raise (`error.amount.*`, a name
  too long) belongs to that form's own field id (`amount`, `flowAmount`, `termsMonthly`, `setReserved`...). `FieldErrorsTest`
  checks that every start matches a message.
- **Several amounts on one form** (goal: target and share; reservation: amount and already reserved; income: amount and expected).
  `error.amount.*` does not say which one, so the controller reads the typed values in the order the service reads them and names the
  first that is no amount (`FieldErrors.firstBadAmount`). On a form with one amount the key start maps straight to it.
- **Budgets.** A refusal of a row form no longer reopens the add form with that row's category selected (the typed amount stays in the row).
- **Pages with several forms.** The account page has four forms that each keep their own refusal (`flowError`,
  `termsError`, `lenderError`, `error`): each has its own `…ErrorField` and the fragments `errorOf` and `fieldErrorOf` take the
  message and the field as parameters. Ids on that page are unique (`flowAmount`, `termsRate`, `lenderIban`...). The change of
  debt kind (`/debt-kind`) names no field.
- **Budgets.** The add form and the row forms share one handler; the row forms use `limit-<category>` and `from-<category>` and
  the row's fold opens when it holds the refusal. The category select of a row does not exist, so a refusal about the category
  names no field there.
- **Offer.** `OfferView.errorField()` asks for the form `offer`; the offer has no *words* field, so `error.rule.text_too_long.words`
  and the scope keys are not in its list.
- **Import preview.** Only `confirmation_required` belongs to a field (the box to tick); `mapping_invalid` and `mapping_incomplete`
  concern several selects, so they stay a refusal of the whole form. The box is now in a `div`, not a `p`, so the message can sit
  under it.
- **Left out: the transaction split and payback forms.** Their rows are repeated fields (`category-1`, `amount-2`...) and the
  services raise an error that says which kind of field (`amount`, `note`) but not which row, and `SplitParts` counts rows after
  it has dropped the empty ones. Marking "the first amount" would point at a field that may be fine. Both keep their box on top as
  before. Giving the exception the row is a change to the domain classes; done in #708 (`708-field-errors-split-payback.md`).

## Assertions

No existing assertion was changed or removed. New: `FieldErrorsPagesTest` (one test per form), a case each in `ReviewPagesTest`
(offer) and `ImportPagesTest` (the box to tick), and cases in `FieldErrorsTest`.
