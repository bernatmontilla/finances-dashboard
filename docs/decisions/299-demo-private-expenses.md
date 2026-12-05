# 299: a company-card purchase, a refund and an own-IBAN expense in the demo data

Part of the demo bundle #556 (follows decision 296, which says the demo had none).

- `DemoData.bookkeepingExpenses(today)` is the list the bookkeeping tool would answer, in the contract's own shape (`Expense`: positive spent, negative a refund):
  a purchase of 38.50 paid with the company card, a refund of 10.00 of it, and 250.00 the business paid to the owner's own private account (counterparty IBAN
  `NL51XMPL0000000001`, an own IBAN, so a one-sided transfer). Every date is this month or last, every name and IBAN is in the fictional table.
- It is delivered through `TransactionService.deliverFromBookkeeping` (the one door of that account, as the real fetch uses), then `IncomeService.ensureBusinessPaidSource()`,
  then `TransferService.recognise()` as the fill already did. The account is created by `AccountService.ensureBookkeepingAccount()`; it is read-only and in no headline.
- The three expenses are also in `DemoData.everything()`, so the table-of-names guard test checks them.
- The list is a method of its own so that #188 can serve the same expenses from a fake source; the fetch then finds them stored and changes nothing.
- A test helper changed, no assertion: `DemoDataTest` picked the lowest income source id for the edit page, which is now the built-in *Paid by the business* (it has no edit
  page and redirects); it picks the lowest one that is not built in.
- The refund has its category by hand (*Groceries*, like the purchase): the demo's rules are for money out, so a refund showed *No category* and lowered the spending of none.
