# 271: refresh the rule columns under a hand choice or a split

Status: built in #271 (owner's request, spec by intake). Narrows #143.

## Decision

`TransactionService.RULES_MAY_RESET_WHERE` now excludes only a row with a "no category" mark (#144). A row with a category chosen by
hand or with a split is set back to `rules_checked = 0` when a field the rules read changes, on the same three paths as #143
(`storeOne`, `CleaningService.derive()`, `repairTruncated()`), and `categoriseNew()` writes the current rule result into `rule_category_id` /
`rule_id` underneath the choice.

- The owner's entries are untouched: `transaction_category`, `transaction_no_category`, `transaction_split`, `transaction_split_part`. Only
  the derived check flag and rule columns change (hard rule 10). What a page shows does not change: a hand choice or a split still decides.
- A "no category" row keeps `rules_checked` and empty rule columns (#144).
- *Apply rules* (`apply`, `walk`, `preview`) still skips rows with a hand choice, a "no category" mark or a split (#88): its preview counts do not change.
- No change in `removeHand`, `removeSplit` logic, `WRITE_CHECKED` (already bound by #273) or the log line (a count only; it now also counts these rows).

## Why

The original request called these columns "not shown anywhere". They are read in three places:

- `removeSplit` brings back the rule columns; with a stale value the row showed an out-of-date category and stayed out of the review inbox.
- `usage().byRule()` and `setBy()` count them (categories, merge and rule-delete pages).
- `CategoryService.delete` refuses a category while a hidden rule column points at it.

Keeping them current is a one-line change of the reset condition, because `WRITE_CHECKED` already handled these rows.

## Changed tests (hard rule 3)

The spec changes the behaviour of four tests of `CategoryServiceTest` that asserted a hand or split row is never set back
(`aRepairedRowWithAHandChoiceKeeps…`, `aRepairedRowWithASplitIsNotChecked…`, and the two `aRowWithAHandChoiceANoCategoryMarkOrASplitIsNeverSetBack…`
tests). They now assert the owner's entries are identical and the rule columns are refreshed; every "no category" assertion is kept.

## Left out (filed separately)

#350 run the rules at once in `removeSplit`; #351 whether the usage counts and the delete guard should count hidden rule columns;
#352 refresh hidden rule columns on *Apply rules*.
