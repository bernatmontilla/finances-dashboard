# 475: review inbox, build-up and import pages in the row style

**Status:** done. **Issue:** #475 (part of bundle #632). Row style: `108-row-layout.md`, `313-plan-pages-new-style.md`.

## What it does

- **Review inbox and accept-all** (`list rows transactions review`): the counterparty is `row-name`, the amount `row-amount`, the date and
  account `row-detail` under them, then the suggestion, the picker and the buttons across the full width. The date line moved from above to
  below the name; the row's id, tabindex, `data-digits`, every form, field name and route are as before, and so is the digit-key script.
  The several-rows pages (`review-counterparty`, `review-several`, the history clean-up) keep their tick-row markup; their pickers are in
  fields (#474).
- **Build-up**: the counted accounts, the reservations, the reserved lines of the after-tax source and the not-counted accounts are
  `list rows buildup` (`row-name`, `row-amount`). The figure, its age and the stale mark stay together in `row-amount` (hard rule 9).
- **Explanations folded (left over from #361)**: the intro of the page and the intro of *Not counted* are behind a "?". What states a
  fact of the figure (the gross note, what the source holds back, *not enough history*, the mismatch notice) stays visible.
- **Import**: the refused rows of the preview and the report, and the four counts of the report, are `list rows`; the settings and column
  choices of the preview are fields (#474), the intro of the upload page is behind a "?".

## Not changed

No calculation, route, form field, message text or stored row. No assertion of this part was changed (the ones the bundle changed are in `474-form-style-everywhere.md`).
