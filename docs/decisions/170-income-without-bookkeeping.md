# 170: the private-expenses account is never income

A positive row on the private-expenses (bookkeeping) account is a refund of private spending that was paid from a business account, not income.

- Both income queries of `IncomeService` (`month` and `candidate`) leave the account out with `a.source <> 'bookkeeping'`, the same test `FixedCostService`, `FixedCostProposalService`, `TransferService` and `TransactionService` use. No column or flag was added.
- `link` and `unlink` on such a row are refused with the existing `NOT_INCOME`, so a hand action cannot make it income either.
- An `income_choice` row that already exists on a bookkeeping transaction is not deleted (hard rule 10): the query ignores it, and `decide` can still remove it.
- `basis()` and `IncomeAttribution` are unchanged: `basis()` already reads `accounts.list(false)`, which leaves the account out, and the forecast reads income only through `IncomeService.month`.
- Skipped: a guard test that scans SQL text for the exclusion (brittle), and the optional forecast test.
