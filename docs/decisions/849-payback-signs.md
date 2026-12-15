# 849: signs on the pay-back pages

Issue #849, found in the hand check of #839 (`839-accessibility-check.md`).

- Both pay-back pages write an amount through `AmountText.signed` (#823): `CandidateRow.amount` and `PaybackForm.amount`. The green
  `incoming` class is only a cue for money in; `PaybackForm.incoming` (amount above zero) decides it, because the page can be opened
  for any row. An expense shows `− €7.50` in the text colour, zero shows `€0.00`.
- The figure inside the sentence "can be at most …" stays the plain `Money.format()` (`PaybackForm.most`): figures in sentences carry
  no sign.
- Opening the page of a row that cannot pay back saves nothing, so "Nothing was saved" was wrong there. A refusal on GET is now a
  notice (`id="refused"`, class `notice`, no `role="alert"`) with new `payback.refused.*` texts; a refused POST keeps its `error.payback.*`
  alert with "Nothing was saved". A refusal reason that has no notice text (none today) falls back to the error.
- The picker uses the shared `ul.rows` grid (name and amount on the first line, description and date below) instead of its own wrapping
  flex line, which let the amount drop below its row at 1280 px. The 44 px tap height of the link stays.
- No route, form field, stored value, export or calculation changed.
