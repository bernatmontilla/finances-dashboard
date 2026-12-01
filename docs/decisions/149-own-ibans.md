# 149: own IBANs that are not accounts in the dashboard

## What was decided

- **The list is the owner's data, in its own table.** `own_iban` (migration V24: id, unique compact IBAN, name, scope `private` or
  `business`, created_at) is written only by `OwnIbanService` from the owner's hand actions. A sync, an import, the recognition and a
  migration never write it (hard rule 10). The backup is the whole database file, so the list is in it with no format change; an older
  backup restores with an empty list. The migration only adds the table.
- **Add and remove only.** No edit: to rename an entry, remove it and add it again (#237 may change that). Both call
  `TransferService.recognise()` at once, as `undoChoice` does, so the change shows without waiting for a sync.
- **Validation on add** uses `AccountService.cleanIban` (spaces and case ignored, compact upper case stored). Refused, nothing stored:
  an invalid IBAN, an IBAN already on the list, the IBAN of any account (archived and bookkeeping ones included), a blank name, a name over
  100 characters (as an account's), a scope that is not private or business. The last two reasons (`NAME_TOO_LONG`, `SCOPE_INVALID`) are not
  in the spec's list; they are the same limits the account form has.
- **Recognition.** A booked row without a hand choice, not on the bookkeeping account, whose counterparty IBAN (same expression as
  before) names an entry is a one-sided transfer (`is_transfer = 1`, `transfer_with` null). The scope rule of #96 holds with the entry's
  scope standing in for the named account's: business to a private entry and a private account from a business entry are income, not
  transfers; private to business shows as crossing scopes.
- **Never paired.** The row keeps `foreign = true` in `pairable()`: the other side is not a transaction here.
- **An account's IBAN always wins.** If an account gets the IBAN of an entry later, recognition ignores the entry (rows can pair by the
  #96 rules) and the page says the entry is an account now and can be removed. `AccountService` is not changed (#236 may refuse or offer
  to move it).
- **Showing it.** New `Transfer.Kind.OWN_IBAN`, with the entry's name in `ownAccountName`; the transactions page shows "Transfer to / from
  <name>" and the cross-scope mark. It is not by hand, so the hand actions work on it as on `OWN_ACCOUNT`. A row marked as a transfer by
  hand stays `HAND`.
- **The page** `/transfers/own-ibans` (in `TransfersController`, no navigation entry, linked from the accounts page and the proposals
  page) lists the entries and has an add form. A GET writes nothing. An unknown id on remove is a 404.
- **Logging**: "Added an own IBAN" and "Removed an own IBAN" only; never the IBAN or the name.

## Tests that follow from the change

- `BookkeepingSourceMigrationTest` and `SettingsBackupPagesTest` move to database version 24, as every migration does. No assertion
  changed otherwise.

## Left for later

The list in the data export zip (#234), an own IBAN in the demo data (#235), the account form and the list (#236), editing an entry (#237).
