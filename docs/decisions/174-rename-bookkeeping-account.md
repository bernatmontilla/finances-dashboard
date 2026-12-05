# 174: renaming the private-expenses account

## What and why

The dedicated account *Private expenses (bookkeeping)* (#117) was fully read-only. Its name is what the owner sees in every transaction list, the
filter and the data export, and the default may not suit them. The name can now be changed; nothing else about the account can.

## Decisions

- **Its own method and its own page**, not a relaxed `update`: `AccountService.renameBookkeeping(id, name)` writes only `name`, only for the account
  with source `bookkeeping`, and refuses any other account with `NOT_BOOKKEEPING`. `update`, `archive`, `unarchive`, `attachToBank`, balances and the
  rest still refuse the account (`BOOKKEEPING`), so scope, kind, IBAN, archive state and source cannot change, whatever a form posts.
- **Page**: `GET`/`POST /accounts/{id}/rename`, a form with the name field only (`account-rename.html`). `GET /accounts/{id}/edit` of the account still
  redirects to its page, so the old read-only behaviour of the edit form is unchanged. The account page shows a *Rename* button instead of the edit,
  archive and balance actions. For any other account the rename URL redirects to the ordinary edit form.
- **The name is cleaned like any account's** (`cleanName`: trimmed, not empty, at most 100 characters). Names are not unique anywhere in the app.
- **Nothing depends on the default name**: the account is found by its source (`bookkeepingAccount()`, `ensureBookkeepingAccount()`), never by name,
  so a later answer from the source keeps the renamed account. The constant `BOOKKEEPING_ACCOUNT_NAME` is only the name of a new account.
- **Nothing the owner entered is touched** (hard rule 10): one `update account set name`.
- **Texts**: the read-only notice now says only the name can be changed; `error.account.bookkeeping` keeps its text, it still describes the refused
  actions.
