# 359: rules that contradict their account after a scope change

Plan round 5, decision 8: a scope change is allowed with a warning that lists the rows and the rules of the old scope, and such
rules are flagged on the rules page. #358 built the rows; this builds the rules.

- `RuleMatcher.contradicts(rule, accountScope)` is the one definition: the rule has an account limit, and its scope limit or its
  category's scope is set and differs from the account's scope. A rule without an account limit never counts (its scope limit
  only makes it apply elsewhere). The warning (`CategoryService.outOfScopeRules`, with the new scope) and the flag on the rules page
  (`CategoryViews.ruleRows`, with each account's current scope) use it, so they cannot disagree.
- The warning keeps #358's two-step flow and its condition (scope differs, no matching `confirmScope`); it now also shows when only
  rules are affected. All affected rules are listed, with their place in the rules page order, never the stored position.
- The flag is computed on read, with no stored mark: fixing the rule, or changing the scope back, clears it. Nothing the owner
  entered is changed or deleted (hard rule 10). `RuleMatcher.matches`, `CategoryService.validate` and `AccountService` are untouched,
  so the rule form still refuses saving a flagged rule unchanged.
- No migration, no dependency, no logging.
