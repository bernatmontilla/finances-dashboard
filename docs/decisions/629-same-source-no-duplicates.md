# 629: "Same source, keep the history" lists an answer once

Follow-up to `45-after-tax-source-change.md`, from the review of #627.

## Problem

An answer of the new source that equals a set-apart value is stored again (it is another source, #45). After "Same source, keep the history" both
rows are current, so `history()` and `after_tax_values.csv` listed that answer twice.

## Decision

`AfterTaxStore.keepOldHistory` runs in the transaction `AfterTaxService.keepOldHistory` already opens. Before it stamps the set-apart rows it deletes
each row of the current source (and its `after_tax_reserved` lines) that `AfterTaxValue.sameAnswerAs` a set-apart row, the rule `record` uses.
The set-apart row stays, so the older id is kept. Rows of the current source that match no set-apart row are untouched.

- The return value is still the number of set-apart rows made current; the deleted rows are not counted.
- Only the owner's "Same source" answer deletes anything here, and only a row that repeats an answer already held, so no figure the owner entered is lost (hard rule 10).
- No migration, no contract change; `after_tax_values.csv` and `after_tax_reserved.csv` keep their columns.
- A row that shares its `as_of` with another row of the current source is kept even when it repeats a set-apart answer: `current()` shows the one
  received last, and deleting it could change the figure shown. A listed duplicate in that rare case is better than a wrong figure (found in review).
