# 503: a way out of a refused scope change

Issue #503 (M7, bundle #578). Since #531 a scope change is refused while hand choices or split parts of the old scope remain, and so is un-marking a
transfer whose row carries such a choice. The refusal listed the rows; the owner had to fix each by hand, and for a transfer row the page offered no
way at all.

## Decisions

- **Links.** The refusal of a scope change already linked each row (#515). The refusal of *Not a transfer* (`SCOPE_CHOICE`) now lists the blocking rows too:
  `TransferException` carries their ids (`blocking()`, ids only, never a name or an amount in the exception), and the transaction page shows each as a
  link with its date and counterparty (at most 20).
- **Clear these choices.** The refusal of a scope change has a link *Clear these choices* to `GET /accounts/{id}/clear-choices?scope=<new>`, a page
  that says what would go ("3 hand choices and no splits, holding 0 parts in all") and lists the rows, with a *danger* button posting
  `POST /accounts/{id}/clear-choices`. A GET writes nothing; the confirmation is the page before the post, the pattern of the rule delete page. A plain
  form, no script. After it the owner is sent back to the account form with the new scope selected and a notice "N choices were cleared. You can save
  the scope change now."; the scope itself is not changed by the clearing.
- **What is cleared** (`CategoryService.clearScopeBlockers`, one write transaction, `scopeChangeBlock` first). The blocking rows are found the way the
  save finds them: the account gets the new scope and the transfers are recognised again inside a transaction that is always rolled back, then
  `outOfScopeChoices` runs over the account and over the rows the recognition un-flagged on any account. Of those rows: the hand choice whose category has
  a scope of another than the one the row is judged against (the new scope on the changed account, the own account's on any other), and the split that
  holds such a part. **A split goes as a whole**, with its no-category and advanced parts (a split with a part missing would not add up). **A hand choice
  hidden under such a split goes with it** when it would block once the split is gone; otherwise the owner would be refused again at once after being
  told they could save. A split with a repayment linked to one of its advances stays (the owner unlinks that first, #156) and is counted as *kept* in
  the page and the notice. No rule, no other choice, no other split, no note and no other account is touched. The rule result of a cleared row needs no
  re-run: the rule columns under a hand choice or split are kept current (#271, #352), and the scope change resets them as before (#269).
- **Only what the owner saw is cleared.** The confirmation form posts the counts it showed (`choices`, `splits`); the post recomputes the plan and, when the
  numbers differ, clears nothing and shows the confirmation page again with the new ones. The confirmation text says that the notes of those parts and the
  names advanced parts are for go with the split.
- **It is not a loss under hard rule 10**: the owner starts it, after a confirmation that says how many choices and splits go. The log line holds counts only.
- **A choice hidden under a transfer row.** A transfer row shows no category, so the category section stays hidden. Only when its hand choice is of
  another scope than its account's (`TransferService.withChoiceOfAnotherScope`) and no split hides it, the page shows a section with the category name,
  why it is still stored, and *Remove this category choice* (`POST /transactions/{id}/category/remove`, which exists). A hidden split already shows in the
  split section on a transfer row, with *Remove split*.
- **The pre-check before the rules warning** (`AccountsController.update`) uses `scopeChangeBlock`, the dry run, instead of `outOfScopeChoices`, which
  skips transfer rows. Including the un-flagged transfer rows was simple once the dry run existed (the clear action needs it anyway), so the note of
  `531-scope-change-refused.md` ("the owner never confirms a change that is then refused") is true now, and says so.
- **The missing test**: a split part of another scope on the other account of a pair blocks the change
  (`aSplitPartOfAnotherScopeOnTheOtherAccountOfAPairBlocksTheChange`).

## Left out

Moving a blocking choice to a category for both scopes in one step; clearing from the transactions list; clearing for the rules warning.
