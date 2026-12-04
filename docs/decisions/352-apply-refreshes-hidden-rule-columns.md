# 352: *Apply rules* refreshes the hidden rule columns

Owner decision of planning round 5 (`plan-round-5.md`, point 7): yes, and the preview counts only rows whose visible category changes.

## Decisions

- `walk` (preview and apply) now also reads rows with a hand choice or a split; only a row with a "no category" mark is still not read (its
  columns stay empty, #144). Such a row's `rule_category_id`, `rule_id` and `rules_checked` are brought to the current rules' result.
- **Counting:** a row under a hand choice or a split is written but never counted, in the preview or in the result of apply, so the
  preview and the apply still agree and both count only what changes what shows. Rows that show their rule result count as before.
- **The write guard:** a row that showed its rule result when it was read is left alone, and not counted, when the owner chose by hand or split it
  in between (as before). A row that was already under a choice or a split has only its hidden columns refreshed, bound like every other write
  to the old rule columns and to the four values read (#344).
- The owner's entries (`transaction_category`, `transaction_split`, parts, marks) are untouched (hard rule 10). No migration, no new text.
- Transfers are not treated specially here (unchanged); #507 is about them.

## Changed assertions (hard rule 3)

`applyingTheRulesAndRememberingARuleDoNotChangeASplitRowOrItsParts` and
`aSplitRowIsNotInTheInboxNotCountedByTheOverviewAndNotChangedByApplyingRulesOrRemembering` asserted the hidden rule columns under a split stay as they
were; the spec changes that, they now assert the columns are refreshed while the split, its parts and what shows are unchanged. The text
of decision 271 ("*Apply rules* still skips rows with a hand choice …") is superseded for the columns only.
