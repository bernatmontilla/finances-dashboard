# 358: a scope change that leaves hand choices of the old scope warns first

> **Superseded by [531-scope-change-refused.md](531-scope-change-refused.md):** the change is refused, the confirm path
> (`confirmScope`, *Change the scope anyway*) is gone. What follows is what #515 built.

Decision 8 of `plan-round-5.md`: changing an account's scope is allowed, with a warning; nothing the owner
entered changes. This issue is the rows part (hand choices and splits); the rules part is #359.

- **Two steps, no script.** `POST /accounts/{id}` with a scope that differs from the stored one asks
  `CategoryService.outOfScopeChoices`. When it finds rows, nothing is saved: the form is shown again (200) with the
  list, a hidden `confirmScope` and the button *Change the scope anyway*. A POST whose `confirmScope` equals the
  posted scope saves through the existing path (#269 reset and re-run included). If the owner changes the select
  again, `confirmScope` no longer matches and the check runs again. The other field checks still run on the confirmed
  save (400 as before).
- **What counts**: a hand choice, or a split part, whose category has a scope different from the new one. A category
  for both scopes, a rule result, a "no category" mark and a row on another account never count. A hand choice under
  a split does not count: the split decides the row (decision 99). Rows are listed once.
- **Size**: the page lists 20 rows (newest first, date, counterparty, category names, a split marker, a link to the
  transaction) and "and N more". No amount.
- **`setSplit` keeps a held category of the old scope**, like an archived one (decision 99), so a split can be saved
  again after the scope changed without forcing a change the owner did not mean. A different category that does not
  fit is still refused. `setHand` is unchanged.
- **Where**: the check is in `CategoryService`, called from the controller; `AccountService.update` and its #269 reset
  are untouched, so the `accounts` package stays free of category knowledge. No migration; nothing is written.
- Skipped: a lasting mark on such rows (#502), bulk fixing (#503).
