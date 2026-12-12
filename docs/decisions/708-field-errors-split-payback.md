# 708: field errors on the transaction split and payback forms

**Status:** done. **Issue:** #708 (left out of #651, bundle #693). Same pattern as `651-field-errors-other-forms.md`.

## What it does

A refusal that is about one field of one row of the split form (`/transactions/{id}/split`) or the payback form
(`/transactions/{id}/payback`) is shown beside that field, with the sign, the field gets `aria-invalid="true"` and
`aria-describedby="<id>-error"`, and the box on top gets *Go to the field*. A refusal about the form as a whole stays in the box on
top only. Message keys and texts, status codes, routes and input ids are unchanged.

## Decisions

- **The split row is the position in the posted list.** `SplitParts.build` numbers by the index in the rows it was given, not among
  the rows left after it drops the empty ones. After a refusal the form shows exactly the typed rows numbered `i + 1`, so the number
  is the `N` of `category-N`, `person-N`, `amount-N`, `note-N`. `CategoryException.row()` (1-based, 0 = none) carries it; the message
  is unchanged and never holds it (hard rule 11). `SplitParts.Part` keeps its row so `CategoryService.setSplit` can name it when a
  category is unknown, archived or of the other scope, and the first advanced row when an advance is not allowed.
- **The field id is `field + "-" + row`** (`CategoryViews.splitErrorField`), only for a known kind of field and a row above 0.
- **Whole-form refusals, no mark:** the sums (`SPLIT_SUM_SHORT`, `SPLIT_SUM_OVER`), the remainder ones (`SPLIT_REMAINDER_ZERO`,
  `SPLIT_REMAINDER_NEGATIVE`: the empty last field is not where the mistake is), too few or too many rows, a transaction of zero, a
  transfer, a repayment, a settled advance and the scope check inside the database transaction.
- **Payback: by advance id, not by position.** The form is shown again from `AdvanceService.openFor`, which need not be the posted
  order. `AdvanceException.advanceId()` names the advance whose amount was refused (`AMOUNT_INVALID`, `MORE_THAN_OPEN`) and
  `AdvanceViews.payback` marks the row that shows that advance. `NOTHING_FILLED`, `SUM_OVER`, `DUPLICATE_ADVANCE`,
  `UNKNOWN_ADVANCE`, `WRITTEN_OFF` and the refusals of the row itself name no field.
- No new message text: the existing keys read correctly beside a field. `FieldErrors.java` is not used: the field comes from the row.

## Assertions

No existing assertion was changed or removed. New: cases in `SplitPartsTest`, `CategoryServiceTest`, `AdvanceServiceTest` and three page
tests in `AdvancesPagesTest`.
