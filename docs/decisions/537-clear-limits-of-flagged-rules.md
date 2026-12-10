# 537: remove the account limit of all flagged rules in one click

Left out of #359 (`359-rules-after-scope-change.md`), in the way #503 gave rows a way out
(`503-scope-change-way-out.md`). Part of bundle #640; the owner's answer in planning round 6 is *yes*. Release: minor.

## What changed

The rules page, when it flags rules as never matching, has a link *Remove the account limit of the rules that never match*. It opens
`GET /rules/clear-limits`, a page that lists the flagged rules and says what happens; a *Remove the account limit of these rules* button posts
the ids it listed to `POST /rules/clear-limits`. Afterwards the rules page says how many rules lost their limit.

## Decisions

- **A GET writes nothing.** The page before the post is the confirmation, the pattern of the rule delete page and of #503. A plain form, no script.
- **Only what the owner saw.** The post carries the ids of the listed rules. `CategoryService.clearAccountLimits` recomputes the flagged rules
  inside one write transaction (`neverMatchingRules`, the same `RuleMatcher.contradicts` the flag and the warning use) and changes nothing unless
  they are exactly those ids; the page is then shown again with the new list and a message. An empty post changes nothing either.
- **Only the limit is removed.** `account_id` becomes null and `updated_at` is set; the counterparty, IBAN, words, hint, scope limit, direction,
  category and position stay. No rule is deleted (hard rule 10). The rule form's validation is not run.
- **A rule on an archived category is not freed** (`clearableRules`). Since #538 a flagged rule can sit on an archived category; freeing it would make
  it set a category that is no longer offered, which the rule form refuses. It stays flagged; the page says so when nothing else is listed.
- **The rule then applies more widely, and the page says so.** A flagged rule has a scope limit or a category scope that differs from its
  account's, so after the removal it applies to every account of that scope. The warning text says that it can catch more than before.
- **No transaction changes** until the owner applies the rules (`/rules/apply` and its preview), as for every rule change; the done notice
  points there.
- Every account counts as the flag does, archived ones included. No migration, no logging, English messages only.
- **Left out:** a per-rule button (the rule's edit form already does it) and moving a rule to another scope.
