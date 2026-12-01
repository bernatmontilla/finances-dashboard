# 143: re-run the category rules when a field the rules read changes

Status: decided by the lead for M3 (owner delegated), built in #143.

## Decision

A category that a rule gave a transaction is derived data. When a field the rules read changes, the row goes back to
`rules_checked = 0`, and the `categoriseNew()` that follows every sync, import, private-expenses fetch and start-up gives it what the
current rules say.

- **Fields the rules read**: the four values of `CategoryService.ROW_SELECT`: the shown counterparty, the description
  (`coalesce(clean_description, description)`), the IBAN (`coalesce(clean_counterparty_iban, counterparty_iban)`) and the direction (the sign of
  the amount, three values: zero has no direction). A change of anything else (dates, status, raw, reference, `last_seen_at`) sets nothing back.
  Values are compared with `is not`, so a change from or to null counts.
- **Three paths**: the in-place update in `TransactionService.storeOne` (bank sync, CSV import, private-expenses delivery, including a pending
  row taken over by a booked one), `CleaningService.derive()` (only when a clean value really differs, not on every version bump) and
  `CleaningService.repairTruncated()`.
- **Which rows**: `TransactionService.RULES_MAY_RESET_WHERE`, one SQL snippet used on all three paths: no hand choice, no "no category" mark
  (#144) and no split. A rule category or no category at all both qualify. A "leave uncategorised" mark (#92) does not stop it; it only keeps
  the row out of the inbox.
- **Only `rules_checked = 0` is written**; `rule_category_id` and `rule_id` stay, so the row keeps showing its old rule category until the next
  `categoriseNew()` writes the new result and no page shows a hole in between.
- **Logging**: one line with a count only (`Set N transactions back for the category rules`), per delivery and per `rederive()`, nothing when the
  count is 0. No name, IBAN, description, category name or amount (hard rule 11). No change to the sync or import message or to the delivery reports.

## Why this is the one place a rule result changes without the #88 preview

#88 says a changed *rule* changes no existing row except through the preview. Here the rules did not change; the *data* did. The rule result
of a row is a function of the rules and of the fields above, so when the fields change the stored result is out of date, exactly as the clean
text is when the patterns improve. Waiting for the owner to run *Apply rules* by hand would show a wrong category in the meantime, and the
preview would count the row as "changed" for a reason the owner cannot see.

## What is never set back (hard rule 10)

A row with a category chosen by hand, a "no category" mark or a split keeps `rules_checked`, `rule_category_id` and `rule_id` as they are on all
three paths. Their rule columns may be out of date underneath the choice; that is harmless: `removeHand` already runs the rules on that row at once.

## Consequences

- A row that loses its rule category comes back into the review inbox, unless it has a "leave uncategorised" mark.
- #113's side effect (a repaired row that already showed a category by rule was not looked at again) is replaced by this.
- Not done (filed as separate issues): a change of an account's scope, a report of changed categories in the messages, refreshing rule columns
  under a hand choice.

## Known limit

`categoriseNew()` reads a batch outside its write transaction and writes `rules_checked = 1` bound only to `rules_checked = 0`. A delivery that changes a
field in the gap between that read and write finds the row already at 0, so its reset does nothing, and the pass then writes the result of the old values.
The window is small and only derived columns are affected; fixing it means binding the `categoriseNew` write to the values it read, a change in
`CategoryService` that this issue left alone: #273.
The delivery's log line is written inside the delivery's transaction, so if later work of the same delivery rolls it back, the count was too high (only a count).
