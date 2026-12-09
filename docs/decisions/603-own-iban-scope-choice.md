# 603: removing an own IBAN, or changing its scope, is refused while it would free a row with a choice of the other scope

Follows `531-scope-change-refused.md` (refuse, as for an account's scope change); the round-6 note on bundle #633 says so.

- **The gap.** `OwnIbanService.remove` and `update` (scope) run `TransferService.recognise()`. A row that was a transfer because it named the
  entry stops being one, and a hand choice or split part that was hidden under the transfer shows again. When its category has a scope that is set
  and differs from the scope of the row's own account, it counted as spending of that account under a category of the other scope.
- **The check** is `CategoryService.saveUnlessItFreesChoices(limit, save)`: in one transaction (and `synchronized` with the writers of the owner's
  choices) it records the rows with `is_transfer = 1`, runs the save (which recognises), and asks `TransferService.withChoiceOfAnotherScope` about
  every row that went from 1 to 0, the one query of #531. Any hit throws `ScopeChangeRefused`: the entry and the recognition roll back together,
  nothing is saved. The save is handed in so the `accounts` package stays free of category knowledge, as in #531.
- **The answer.** The controller answers 400 on the page the owner came from (the list for a removal, the edit page for a scope change) with the
  rows listed, newest first, a link each, the categories that do not fit, "and N more" (20 rows, no amount, no name logged). The message says to
  remove or change those choices, or move them to a category for both scopes, and try again.
- **Not a clear button.** The owner's other choice in the issue (clear the choices as #503's *Clear these choices* does) is not built: the list
  links each row, where the choice is removed (#503 shows a hidden choice with a way to remove it). The refusal is the same shape for both
  options, so a clear page can be added later without changing it.
- **Only a freed row counts.** A change of the name only, a scope change that frees nothing, and rows that stay transfers never refuse. A row freed
  with a choice that fits its own account's scope, a rule result or a "no category" mark does not block.
- **Left as is.** Adding an entry cannot un-flag a row (it only adds evidence), so `add` is not checked. Existing rows are not touched (hard rule 10).
