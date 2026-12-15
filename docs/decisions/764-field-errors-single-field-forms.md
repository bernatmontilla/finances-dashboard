# 764: field errors on the single-field forms

The bookkeeping account rename, the built-in income source rename, the category merge and the advance
write-off showed a refusal only in the box at the top. They now follow the pattern of #651 and #728: the box
keeps the message and links to the field, the message is repeated under the field with its sign, and the field
has `aria-invalid="true"` and is described by it.

- `FieldErrors` gets two forms: `merge` (`error.category.same_category`, `archived`, `scope_conflict` and
  `error.rule.unknown_category` name `target`) and `write-off` (`error.writeoff.category` names
  `writeoff-category`). The two renames reuse the existing `account` and `income` forms (`name`).
- A refusal of the form as a whole (`error.account.not_bookkeeping`, `error.income.not_built_in`, the in-use
  refusals) names no field and shows only the box.
- Status codes, messages, field ids, defaults and validation rules are unchanged: the renames still answer 400,
  the merge and the write-off still answer 200 (changing that is a separate decision, #822).
- The write-off box now uses the shared `errorOf` fragment (same text, plus the link); `WriteOffForm.errorField()`
  derives the field from its error key.
- Left out: the payment choice lists (#819), pages with a form per row (#820), the settings pages (#821).
  `rules-apply` has one hidden input and one whole-form refusal, so it needs no change.
