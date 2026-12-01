# 269: an account's scope change sends its rows back to the category rules

Status: decided in the spec of #269, built there. Follows [143](143-rerun-rules-on-changed-fields.md), [271](271-refresh-rule-columns-under-choices.md) and
[344](344-bind-other-rule-writes.md).

## Decision

The rules read the scope of a row's account (a rule's own scope limit and the scope of its category, `RuleMatcher`). The scope changes only
through the account edit (`AccountService.update`), and nothing told the rules.

- **Reset**: when `scope` differs from the stored one, `AccountService.update` adds one statement in its own transaction:
  `update transactions set rules_checked = 0 where account_id = ? and rules_checked = 1 and <TransactionService.RULES_MAY_RESET_WHERE>`.
  The same rows as #143 and #271: everything of that account except a row the owner marked "no category". Only `rules_checked` is written, so a
  hand choice, a split, a "leave uncategorised" mark and the rule columns themselves stay until the new result replaces them. Other accounts are
  untouched; editing only the name, kind or IBAN, or saving the same scope, writes nothing.
- **Rules run at once**: `AccountsController.update` calls `CategoryService.categoriseAfterChange()` after the commit, after
  `transfers.recogniseAfterChange()` (the order of start-up). It is `categoriseNew()` with the failure handling of `recogniseAfterChange`: a
  `RuntimeException` is logged by its class only and never undoes the edit; the next sync, import or start-up catches up. It logs the count
  (`Looked at the category rules for {} transactions`) when above 0, as `catchUpAfterChange` does. A refused form categorises nothing.
- **Race closed**: `READ_VALUES_UNCHANGED` gets a fifth value, the scope of the row's account as the writer read it. All five writers of
  `rules_checked = 1` (`categoriseNew`, `walk`/`apply`, `removeHand`, `rememberRule`) share it, so one that read a row before a scope change
  cannot write the old-scope result and `rules_checked = 1` after the reset. A refused write is not counted and the row stays at 0.
  `account_id` stays unbound: a transaction never changes account.

## Left out on purpose

- Hand choices and splits whose category belongs to the old scope (#88 says a category of one scope is never set on an account of the other):
  filed as #358. The owner's data is kept either way (hard rule 10).
- Rules whose account limit and scope limit contradict each other after the edit: filed as #359.
- The bookkeeping account cannot be edited, so it is never reset by this path.

## Choices

- Nothing is logged in `AccountService` (its Javadoc promises it). The only new log line is the count above (hard rule 11).
- No dependency, no migration. No existing assertion was changed.
