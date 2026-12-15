# 768: the transactions list marks its age as out of date

Closes the gap named under *Known and left* in `726-transactions-and-accounts-lists.md` (hard rule 9:
stale shown as stale).

## What was decided

- **Same rule as the accounts list.** The standing of each active account is `FreshnessService.stale(accounts.list(false))`,
  the call `AccountsController` makes. Failed sync, expired consent, bank sync too old and a manual or
  CSV balance not updated all count. Nothing in the domain changed.
- **Same accounts as the list age.** `TransactionViews.oldestDelivery` and the new `listStale` share one
  helper (`covered`): the accounts the filter names, else the active ones of its scope, else every active
  one. The age and the mark cannot disagree about which accounts count.
- **One mark.** With several stale covered accounts the reason of the lowest account id is shown (the
  tie-break of `FreshnessService.firstStale`).
- **Archived accounts named in the filter carry no mark**: they have no standing, the accounts list marks
  none either.
- **Shown also when nothing was delivered** (age line *No transactions delivered yet*): a stale covered
  account is stale all the same. Not shown for an invalid filter (no list line then).
- The mark is the existing `fragments :: stale` (`<details class="stale">`, the words *out of date* and a
  sign), placed after the age in `.list-line`. No new text, URL or figure.

## Left out

- A mark per account in the *Last delivery per account* fold: #792.
- The same on the account page's own list: #793 (with #755).
