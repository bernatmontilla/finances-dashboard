# 351: usage, set-by and the category delete guard count only what shows

Owner decision of planning round 5 (`plan-round-5.md`, point 7): yes. Builds on 151 (transfers out of set-by) and 271 (rule columns kept
under a hand choice or a split).

## Decisions

- **What shows** (`CategoryService.RULE_RESULT_SHOWS`): a rule result counts only for a row that is not a transfer between own accounts, has
  no hand choice and no split (a "no category" mark keeps the columns empty). A rule result under one of those is hidden.
- **`usage(id).byRule()`** and **`setBy(ruleId)`** use it. The count of a rule's delete confirmation and the usage of the categories and merge
  pages therefore no longer include hidden rows. They count again when the transfer is freed or the hand choice or split is removed.
- **The delete guard** counts the same way: a category whose only rule results are hidden can be deleted. Those rule columns are derived data, so
  `delete` empties `rule_category_id` and `rule_id` of the hidden rows inside its transaction before the delete statement, whose own `not exists`
  guard still stops the delete if a result that shows appeared in between. A hand choice or a split part of the category still stops it (owner
  data, hard rule 10). When the hand choice or split is later removed, the row has no rule result until the rules run again on it
  (`removeHand`, `removeSplit` and *Apply the rules* do).
- `merge` is unchanged: it moves every rule column, hidden or not.
- Archiving was never blocked by rule results, only by rules.

## Differences from earlier assertions

`aHandRowWhoseRuleNoLongerMatchesDropsOutOfTheRuleCounts` asserted `byRule() == 1` and `setBy() == 1` for a rule result under a hand choice;
the spec changes that, they are 0 now (named in the PR, hard rule 3). Decision 151's line "a row where the rule matched but the owner's hand
choice wins still counts" no longer holds.
