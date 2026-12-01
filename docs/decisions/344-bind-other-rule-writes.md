# 344: bind the writes of `apply`, `removeHand` and `rememberRule` to the values they read

Status: decided in the spec of #344, built there. Closes the *Still open* of [273](273-bind-categorise-write.md).

## Decision

The three other writers of `rules_checked = 1` in `CategoryService` read a row outside a write transaction and write later, so a delivery that
changed the shown counterparty, description, IBAN or direction in between lost its reset to 0, as in #273. Each write is now also bound to
those four values as the writer read them, through one shared condition, `CategoryService.READ_VALUES_UNCHANGED` (on the alias `t`; its
parameters come from `readValues(Subject)`). `WRITE_CHECKED` of #273 is built from the same condition, so the five writes cannot drift apart.
The values come from the `Row` each method already holds: no new read.

- **`walk()` (and so `apply()`)**: the update is `update transactions as t`, keeps its bound to the old rule columns and its three `not exists`
  (hand choice, "no category", split), and adds the condition. It is **not** bound to `rules_checked`: the walk reads rows at 0 and at 1, and the
  four values alone catch every reset a delivery or `CleaningService` makes (both reset only when one of them changes). A refused row is not
  counted (`done == 1`) and not retried in the same apply. `preview()` writes nothing and is unchanged.
- **`removeHand()`**: the write is bound to the id and the condition. A refused write is not retried: the row stays at 0 and the `categoriseNew()`
  after the delivery (behind the same lock) gives it its result. The owner's choice is deleted in any case.
- **`rememberRule()`**: the write keeps `REVIEW_INBOX_WHERE` and adds the condition. A refused row is not counted in the returned number.

## Left out on purpose

- `setNone()` writes `rules_checked = 1` bound to the id, but it reads nothing first (one transaction), and a "no category" row is never reset
  (`RULES_MAY_RESET_WHERE`).
- `deleteRule()` never sets `rules_checked`.
- The account's scope and `account_id` are not bound, as in 273 (the scope is bound in #269; `account_id` never changes).

## Choices

- Nothing new is logged (hard rule 11). No dependency, no migration. No existing assertion was changed.
- The tests (`CategoryServiceTest`, after the #273 section) simulate a delivery with `manager.fireAt` / `beforeBegin` and set `rules_checked = 0`
  in it, as the real delivery does.
