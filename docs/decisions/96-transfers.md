# 96: transfers between own accounts

## What was decided

- **Storage follows the #81 and #88 split.** Which rows are a transfer is derived data: `is_transfer` and `transfer_with` (the other side
  of an automatic pair) on `transactions`, written only by `TransferService` and recomputed from scratch by `recognise()`. What the owner
  decides is a table of its own, `transfer_choice` (`transfer` or `not_transfer`, with the partner when a pair was broken by hand), written
  only by the three hand actions; a delivery, an import, a sync and the recognition never write it (hard rule 10). The backup is the whole
  database file, so pairs and choices are in it with no format change. The migration (V16) only adds; it marks no row.
- **Every sum asks one thing: `t.is_transfer = 0`.** Totals, the category filters, reservation close candidates and fixed-cost detection.
  A new sum of spending or income must add it (`docs/gotchas.md`).
- **Evidence is the IBAN, never the amount.** A row's counterparty IBAN is `coalesce(clean_counterparty_iban, counterparty_iban)`, compacted
  and upper-cased, compared with the IBANs of the accounts (archived ones included). Two rows pair when they are on different own accounts,
  have opposite amounts in exact cents, are booked at most `PAIR_DAYS` (4) days apart, and at least one IBAN names the other's account,
  while neither names a third own account. Four days covers Friday to Tuesday and is below a week, so equal weekly transfers never pair
  across weeks. Two unrelated payments of the same amount are never paired; proposing them is left for later.
- **Stable and deterministic.** Pairs that are stored and still hold are kept first; new pairs form in booking date, id order of the
  outgoing side, the closest date winning, then the lowest id. A delivery that changes an amount or an IBAN drops the pair at the next run.
  A row whose IBAN names an own account but that has no pair is a one-sided transfer (the other account has no transaction here).
- **Business to private is not a transfer.** The issue says every move between the scopes is one; `docs/product/PRODUCT.md` says money the
  business pays to the owner is income on the private account. Private to business is recognised and shown as crossing scopes. The owner can
  still mark either side by hand. **This is the point the owner may overrule.** Consequence: a business to private payment is no longer
  excluded from fixed-cost detection and can be proposed as a business fixed cost.
- **Pending rows are never transfers**, since a sync may delete them. Recognition reads only booked rows without a hand choice.
- **Hand actions**: *Mark as transfer* (a one-sided transfer that recognition never undoes), *Not a transfer* (on a pair both sides get
  `not_transfer` and remember each other; they count again and are not paired again), *Let the dashboard decide* (removes the choice and the
  partner's, then recognises again). Pairing two rows by hand is slice 2.
- **A transfer has no category.** It shows its transfer label instead; the category form is hidden; `setHand` refuses (`TRANSFER`); category
  filters leave it out and *Transfers* lists only transfers. A hand category set earlier stays in `transaction_category` and shows again
  after *Not a transfer*. The rule columns are still filled.
- **When it runs**: after the clean fields are derived and before fixed costs are proposed, in a sync and in an import (its own try, never
  failing them, logging the exception class only), and once at start-up before the rules look at new rows.
- **Confirmed fixed costs are matched as before** (`windowCharges` is not touched): a fixed cost to savings is the owner's own choice.
- **Logging**: counts and exception classes only; no IBAN, amount, account name or counterparty.

## Tests that follow from the change

- `BackupServiceTest` and `SettingsBackupPagesTest` move to database version 16, as every migration does.
- `FixedCostProposalServiceTest` recognises transfers after each delivery it makes, as a sync and an import do before they look for fixed
  costs; no assertion changed.

## Left for later

Hand pairing and proposals for amount-only matches (#148), own IBANs that are not accounts in the dashboard (#149), recognising right after
an account changes or a restore (#150), the rules page count (#151), totals per scope over time (M4).
