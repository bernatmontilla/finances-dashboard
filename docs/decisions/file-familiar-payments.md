# Payments to a familiar payee are filed automatically

**Asked by:** the owner, 2026-12-23, after a review of the product: everything as automatic as possible, and yes to
filing a payment without asking once the same category was chosen for that shop twice. This changes the rule of
`PRODUCT.md` that a suggestion never sets a category by itself; the page is updated in the same change.

## What it does

A booked payment that no rule matches, to a payee whose two newest choices are the same category, gets that category and
does not wait in the review inbox. It is marked *filed automatically* wherever its category shows. *To do* lists the
newest ones with one-tap buttons to correct them, and so does the page of the payment itself.

## Decisions

- **Twice means two separate answers.** Rows set in one action (a group, *Accept all*, several ticked rows) share their
  `set_at` and count as one. Accepting a suggestion is an answer. A payment filed automatically is not, so the app
  never learns from itself.
- **Only the two newest choices count** (`FamiliarPayee`). So one correction stops the filing for that payee, and two
  equal answers start it again, under the new category. *No category* and *Leave uncategorised* are choices without a
  category and stop it too. What was filed before stays: a correction changes one payment.
- **A payee** is what it is for a suggestion (#310): the shown counterparty, folded, within one scope. A name that is too
  general for a rule (`RuleOffer.tooBroad`) is no payee.
- **Only money out.** A category on incoming money makes it a refund instead of income and hides an income proposal
  (#677), so money in always asks, and a choice for money in does not count.
- **Not counted either:** choices on a transfer, or on a payment that is split now.
- **Only what the inbox would ask about.** Pending rows and rows from before the inbox start date are left alone, so *the
  history is not categorised for the owner* still holds. Rows that already wait are filed as soon as the second choice is
  made, and at the first start after the update.
- **Rules come first.** A row that a rule matches is never filed, also when the owner has not applied that rule yet: it
  waits as before. A row that loses its category because its rule was deleted can be filed, when its payee is familiar and the
  inbox would ask about it (the page that deletes a rule says so). A filed payment that a rule matches later follows the rule when the rules are applied; applying
  them never takes away a filed category that no rule matches. When the rules look at a filed payment again (its name was
  tidied), it keeps its category if that still fits, so a past month does not change by itself.
- **Stored in the rule columns, without a rule:** `rule_category_id` set and `rule_id` null. No other write leaves that
  pair (deleting a rule empties both). Every reader of a category, the merge, the delete guard, the backup and the exports
  work unchanged, there is no migration, and the owner's own table holds only what the owner chose (hard rule 10).
- **When:** at the end of `CategoryService.categoriseNew()` (every sync, import, restore and start) and after each choice
  made outside the history clean-up, whose writes can be undone in one step; the next sync files after those.
- A failure while filing after a choice is logged by its class only and never undoes the choice.

## Left out

- **A category for a shop never seen before, from the bank's shop type** (`merchant_category_code`). Not every bank fills
  it in: count on real data how often it is there first.
- A switch to turn it off, and correcting all earlier filed payments of a payee at once: add them when they are missed.
