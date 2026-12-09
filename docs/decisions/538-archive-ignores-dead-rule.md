# 538: the archive guard ignores a rule that can never match

Left out of #359 (`359-rules-after-scope-change.md`). Part of bundle #640; the owner's answer in planning round 6 is *yes*
(`plan-round-6.md`). Release: minor.

## What changed

Archiving a category is refused while a rule sets it. A rule that is flagged on the rules page as never matching (limited to an account
whose current scope its scope limit or its category's scope contradicts, `RuleMatcher.contradicts`) no longer counts: it catches
nothing, so it does not stop the archiving.

## Decisions

- **One definition.** The guard calls `RuleMatcher.contradicts` with each account's scope as it is now, the same function the warning and the
  flag use, so the three cannot disagree. A rule without an account limit always counts. A rule whose account cannot be found counts too (the
  safe side).
- **Only the archive guard changes.** `usage(id).rules()` still counts every rule, so the delete guard of a category, the merge page and the
  category page show the same numbers as before: a category with a rule is still not deleted.
- **Nothing is changed or deleted** (hard rule 10). The rule stays in place and flagged. Its category is archived, so the rule form refuses it
  unchanged until the owner picks another category, or deletes it, or removes its account limit (#537).
- **A known edge, left as it is.** If the account's scope is later changed back, the rule can match again and sets the archived category,
  which keeps showing in spending as archived (its numbers stay right). Rule matching has never skipped archived categories; changing that is a
  separate decision.
- The check and the write are in `synchronized` methods like the other rule writers; a scope change that commits between the check and the
  archive is not guarded (the same window as for every account change, and the archive itself is the owner's act).
- No migration, no new text, no logging.
