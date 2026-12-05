# 236: the account form and the own IBANs list

Left out of #149 (`149-own-ibans.md`). Part of the bundle #549.

## What was decided

- **Refuse, do not move.** The spec offered two ways: refuse the IBAN, or offer to move the entry into the account. Moving would delete an
  entry the owner made (hard rule 10) as a side effect of saving a form, and would need a confirmation step with its own page. Refusing
  loses nothing: the owner removes the entry on `/transfers/own-ibans` and saves the account again. The message says exactly that.
- **New reason `AccountException.Reason.IBAN_OWN_ENTRY`** (message `error.account.iban_own_entry`, derived from the reason name like the
  others). Nothing is stored when it refuses.
- **Only the hand actions ask.** `AccountService.add` (manual and CSV accounts) and `update` look the IBAN up in `own_iban`.
  `addFromBank` does not: the bank says what its accounts are, and refusing there would stop a bank link. The rule of #149 still holds
  for that case: an account's IBAN wins over an entry and the entries page says the entry is an account now.
- **An IBAN the account already has is never refused on `update`**, so a bank-linked account whose IBAN is also on the list (the case above)
  can still be renamed or changed in scope. Only a *new* IBAN is looked up.
- **No schema change, no new dependency.** `own_iban` is read with one `count(*)`, after a look in `sqlite_master` for the table: a database not
  migrated to V24 yet (the backup tests build one and use the service on it) has no list, so no entry.

## Tests

`AccountServiceTest`: a new account and an edit are refused for an entry in any spacing and case and store nothing; the account's own
IBAN stays editable; a bank account is not refused; removing the entry frees the IBAN.
