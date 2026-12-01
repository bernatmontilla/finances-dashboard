# 144: "No category" chosen by hand

## What and why

A hand choice used to be always a category. The inbox's *Leave uncategorised* (#92, `transaction_review_skip`) only takes a row out of
the review inbox; a later rule, *Apply the rules* or `categoriseNew` can still categorise it. The owner can now choose **"No category
(rules leave it alone)"** on a transaction's page: the row stays without a category until the owner removes the choice.

## Decisions

- **Own table.** `transaction_no_category (transaction_id, set_at)` (V25), written only by `CategoryService` (hard rule 10). V15's
  `transaction_category.category_id` stays `not null`: making it nullable would need a table rebuild and every
  `coalesce(hand choice, rule_category_id)` would fall through to the rule anyway.
- **A marked row keeps its rule columns empty.** This is the one difference from a category choice (decision 88 keeps the rule columns
  under a hand choice). Because they are empty, every reader of `coalesce(hand, rule_category_id)` (spending, budgets, reviews, income,
  the "No category" filter, the CSV category column) sees no category without a change. The writers that keep this true:
  `setNone` (one short transaction: mark, delete category choice, delete skip mark, empty the rule columns, `rules_checked = 1`),
  `categoriseNew` (a marked row gets null, null, checked, also after the cleaning step reset `rules_checked`), `walk` for
  preview and apply (a marked row is neither counted nor written) and `REVIEW_INBOX_WHERE` (so `countCaught` and `rememberRule` skip it).
- **`setHand` removes the mark; `removeHand` removes the category choice and the mark** and then runs the rules on that row; one button.
- **Same checks as `setHand`:** unknown transaction is `NOT_FOUND`, a transfer is refused, a pending row is allowed, a split stays on top.
- **A pending bank row with the mark is kept** (marked no longer reported) like one with a hand choice or a note.
- **Display.** `Assignment.How.NONE_BY_HAND` has no category (`has()` is false); the page shows "No category" with "chosen by you" and the remove
  button. The select has one extra option, value `none`; the controller calls `setNone` for it and redirects without a rule offer.
- **`keptByHand`** counts category choices plus marks; `apply.kept` now reads "Left alone, chosen by you".
- **Left unchanged:** *Leave uncategorised* keeps its #92 meaning and existing skip marks are not converted. `skip` refuses a marked row.
- **Not exported yet:** the marks are not in the data export zip (a new contract entry); filed as a follow-up. They show as an empty category.

## Left out (filed)

The "No category" choice in the inbox row (#255), the marks in the data export (#256), converting existing skip marks (#257), "No category"
inside a split (#258).
