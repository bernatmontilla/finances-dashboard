# 273: bind the `categoriseNew` write to the values it read

Status: decided in the spec of #273, built there. Closes the *Known limit* of
[143](143-rerun-rules-on-changed-fields.md).

## Decision

`CategoryService.categoriseNew()` reads a batch outside any write transaction and writes it later in a short one. Its write is now bound,
besides `t.id = ? and t.rules_checked = 0`, to the four values the rules read, as the batch read them:

- the shown counterparty (`TransactionService.SHOWN_NOW`),
- `coalesce(t.clean_description, t.description)`,
- `coalesce(t.clean_counterparty_iban, t.counterparty_iban)`,
- the direction (`TransactionService.DIRECTION_NOW = ?`, bound to the sign of the amount).

Values are compared with `is` (so null equals null and a change from or to null counts); the direction has three values and zero has none.
The values come from the `Row` the pass already holds: no new read.

## Why a refused row stays at 0

A delivery that changes one of the four values between the read and the write sets `rules_checked = 0`, but the row is at 0 already, so that
reset does nothing. Without the bound the pass then writes the result of the old values and sets 1. With it the write touches nothing: the
row stays at 0 and the `categoriseNew()` that follows every delivery (`synchronized`, so it waits for the running pass) reads the new values.
A refused row is not counted in the return value and is not retried in the same pass; `after` moves past the batch.

## Choices

- `SHOWN_NOW` and `DIRECTION_NOW` of `TransactionService` (the reset of #143) are made public and reused, so the reset and the bound cannot
  drift apart. Nothing else of `TransactionService` changed.
- The statement is `update transactions as t`, so the "no category" subqueries (#144) refer to `t.id`. Their behaviour is unchanged.
- The account's scope and `account_id` are not bound (a changed scope is #269; a delivery never moves a row to another account).
- Nothing new is logged (hard rule 11).

## Still open

The other writers of `rules_checked = 1` have the same window: `apply()`/`walk()` (bound only to the old rule columns), `removeHand()`
(bound to the id) and `rememberRule()` (bound to the inbox condition). Filed as #344; it should reuse this bound.

Closed by [344](344-bind-other-rule-writes.md).
