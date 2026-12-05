# 531: a scope change that leaves hand choices of the old scope is refused

Replaces the "warn, then change anyway" of `358-scope-change-warning.md` (decision 8 of `plan-round-5.md`). The owner's
answer on #358 is **refuse**: after the confirm of #515 a former business account now private counted business
categories in private spending, budgets and the reviews, because `SpendingService` decides by the account's scope.

- **The confirm path is gone.** No `confirmScope`, no button that saves anyway. A POST that still sends `confirmScope`
  is read like any other: the parameter is ignored.
- **What blocks** (the counting rules of #515 stay): a hand choice, or a split part, whose category has a scope that is
  set and differs from the new one. A both-scopes category, a rule result, a "no category" mark and rows of other
  accounts never count; a hand choice hidden by a split does not count (the split decides); rows are listed once.
  New: a transfer row (`is_transfer = 1`) does not count either. It shows no category and the owner cannot remove a
  choice under it, so it would block with no way out. Whether a row is a transfer depends on the scope of its account
  (a move from business to private never is one), so the save runs transfer recognition on the new scope inside the
  same transaction and checks afterwards: a row the new scope un-flags has its choice visible again and blocks; a row
  that stays a transfer does not. A refusal rolls the account and the recognition back together.
- **The other side of a pair** (review round 2, owner decision): recognition re-evaluates every account, so a scope change
  can un-flag a row of *another* account (Savings to business, Everyday to business, Savings back to private un-flags the
  pair, and the business account Everyday would count a private choice). The save therefore records the rows with
  `is_transfer = 1` before the recognition. After it, every row that went from 1 to 0, on any account, whose own hand
  choice or split part has a scope that is set and differs from the scope of *its own* account, blocks as well and is
  listed with the rest (`TransferService.withChoiceOfAnotherScope` is the one query).
- **`markNotTransfer` is checked the same way**: freeing a transfer by hand (both halves of a pair) is refused with
  `SCOPE_CHOICE` while a row it frees carries such a choice; nothing is written. The message says to remove or change that
  choice (or move it to a category for both scopes) first. **Open point for the owner:** the category section of the
  transaction page is not shown on a transfer row (`th:unless="${transaction.transferred}"`), so the page offers no way
  to remove a choice that sits under a transfer; until it does, such a row cannot be freed by hand. (Resolved by #503: such a row shows the hidden
  choice with a way to remove it, and the refusal lists the blocking rows with a link each.)
- **Left open**: any other change that makes recognition un-flag a row (an account or IBAN added or removed, `undoChoice`
  on a transfer marked by hand, a delivery) can still show a hidden choice of the old scope. Those are not scope changes
  of an account and are not checked here.
- **Where the check holds**: `CategoryService.saveUnlessScopeBlocked` runs the check and the account update (handed in
  as a `Supplier`, so the `accounts` package stays free of category knowledge) in one transaction, inside the same
  `synchronized` as the writers of the owner's choices. A request that skips the form, or a choice written between the
  check and the save, cannot change the scope while such rows exist. It throws `ScopeChangeRefused` (rolled back,
  nothing saved). Only a change of the scope is checked; a rename or a kind change never is.
- **The answer**: the form again with status 400 (a refusal, as for every other refused field), the list #515 builds
  (20 rows, newest first, split marker, link, "and N more", no amount) and a message with the number of blocking
  transactions that says removing or changing those choices, or moving them to a category for both scopes, lets the
  change through. No amount, counterparty or name is logged.
- **After the choices are removed** the change saves as before, including the #269 reset of `rules_checked` and the
  re-run of the rules, so the rows get a rule result of the new scope. `SpendingService` therefore never sees a category
  of the old scope on an account after a scope change.
- **Moot**: #502 (a lasting mark on such rows) and #503 (bulk fixing) have nothing to mark or fix, because nothing can be
  saved in that state. Existing rows from before this change are not touched (hard rule 10); they only block a later
  scope change of that account.
- **Existing #358 tests** that asserted the confirm path are changed to assert the refusal: the spec changes that
  behaviour.

- **With #359 (rules)**: the rules of the old scope stay a warning with a confirm button, as #359 built it, because the plan
  flags them on the rules page rather than refusing. Rows refuse first: when rows block, the refusal is shown and the rules
  warning is not, so the owner never confirms a change that is then refused. A confirm never gets past the refusal.
  (Corrected by #503: the first version of that check, `outOfScopeChoices`, skipped transfer rows, so a row the new scope un-flags was only found at
  the save and the owner could confirm the warning and then be refused. The check before the warning is now `scopeChangeBlock`, the same dry run as
  the save, rolled back, so the sentence holds for those rows too.)
