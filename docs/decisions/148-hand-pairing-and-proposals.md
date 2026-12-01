# 148: pairing transfers by hand and proposing amount-only matches

Left out of #96 (`96-transfers.md`). Two ways to make a pair that no IBAN proves, and a stored "no".

## Decisions

- **A hand pair reuses `transfer_choice`.** Both rows get `choice = 'transfer'` and `with_transaction_id` pointing at the other; on
  `transactions` both get `is_transfer = 1` and `transfer_with` pointing at each other. `recognise()` already skips every row with a
  choice and `GUARD` already protects it, so a sync, an import or a restore never undoes it (hard rule 10). *Not a transfer* and *Let the
  dashboard decide* work on it without a change. `Transfer.Kind.HAND_PAIRED` is how it is shown ("Transfer to/from X", "by hand").
- **No schema change for the pair; one table for the "no".** V23 only creates `transfer_rejection (out, in, set_at)`, one row per pair. A
  rejection belongs to the pair, not to a transaction: a rejected row can still be one side of another proposal, and `transfer_choice` holds
  one choice per row. Only `rejectProposal` and `undoRejection` write it.
- **Proposals are derived and never stored**, like the review inbox: two streaming passes (incoming rows by amount, then outgoing rows),
  never all transactions at once. A pair is proposed when both rows are booked, on different non-bookkeeping own accounts, exact opposite
  cents, at most `PAIR_DAYS` apart, neither a transfer nor decided about, **both without any counterparty IBAN**, not from business to
  private (that is income), and not rejected. An outgoing row with two matches is proposed twice; confirming one removes the other.
- **"Without IBAN evidence" means both rows have no IBAN at all.** A row with an IBAN is either recognised by #96 (it names the other
  account) or a payment to somebody else.
- **Hand pairing allows what proposals do not:** business to private can be paired by hand (shown "between private and business"); the owner
  decides per row. Rows already in a pair are neither candidates nor proposed: free them with *Not a transfer* first, so the unique index on
  `transfer_with` never meets a pointer that moves (re-pairing in one step: #227).
- **`pairByHand` is one code path** for the candidate list and for confirming a proposal. It re-checks the rules inside one short
  transaction whose first statement is a write, overwrites an earlier choice on either row (the owner's own newer decision) and stores
  nothing when it refuses.
- **Rejecting is idempotent.** Rejecting a pair that is already rejected succeeds and stores nothing more; rejecting something that is
  neither rejected nor a current proposal is refused with `NOT_A_CANDIDATE` (a stale page or a hand-made request).
- **A rejection does not touch `recognise()`**: IBAN evidence still wins, and it does not stop pairing by hand.
- **The proposals page is `/transfers/proposals`** in a new `TransfersController`, reached from an overview notice (a count of rows from no
  source, so it has no age, as decision 92) and from a link on the transactions page under the *Transfers* filter. No new navigation entry.
- **Logs** carry the fact only ("Paired two transactions by hand"), never an amount, IBAN, account name or counterparty (hard rule 11).

## Differences from the spec

- The database version in `BackupServiceTest`, `SettingsBackupPagesTest` and `BookkeepingSourceMigrationTest` is now 23: the three
  assertions name the newest migration, and the spec adds one.

## Left out

Filed as #226 (data export), #227 (re-pair out of an automatic pair), #228 (possible-transfer mark in the list) and #229 (proposals by
counterparty name).
