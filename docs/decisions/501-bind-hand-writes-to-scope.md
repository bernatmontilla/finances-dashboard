# 501: bind the hand-choice writes to the account's scope as it is when they write

Same kind of fix as [273](273-bind-categorise-write.md) and [344](344-bind-other-rule-writes.md).

## Decision

`setHand`, `setHandForCounterparty` and `acceptSuggestions` read the account's scope before their write transaction. The writes are now
`insert ... select ... from transactions t where ...` with `FITS_SCOPE_NOW`: the category is for both scopes, or its scope equals the
scope of `t`'s account at the moment of the statement. So a scope change that committed in between lets nothing of the old scope in.

- `setHand`: when the insert writes no row, the transaction throws `SCOPE_CONFLICT` (or `NOT_FOUND` when the row is gone) and rolls back; nothing was written before it.
- The two bulk writers leave such a row alone and do not count it, as they already do for a row that left the inbox (hard rule 10).
- `setSplit`: after its first write (which holds SQLite's write lock, so nothing can change the scope any more) it reads the account's scope
  again; if it is not the one the parts were checked against it throws `SCOPE_CONFLICT` and the rollback undoes the first write. A save
  refused for a scope change that did not matter is retried by the owner on the reloaded page.
- `setHandForOlderGroup` already binds `a.scope = ?` to the scope it read; `leaveOlderGroup` and `setNone` set no category.
