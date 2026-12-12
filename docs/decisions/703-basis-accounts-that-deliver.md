# 703: only accounts that can deliver transactions count in the basis

Decided by the owner in planning round 8 (comment on #703, plan #714).

## Rule

The age line of *Fixed costs still to come*, *Budgets* and income rests on the accounts that can
deliver transactions: an account linked to a bank (`Source.BANK`), the account of the
private-expenses source (`Source.BOOKKEEPING`), or any account that holds at least one transaction
(any status: pending, a transfer or one no longer reported all count; the same count as
`TransactionService.storedCount`). A manual account that only ever has typed balances does not
count: it has no delivery to wait for, so the line no longer says *No transactions delivered yet*
for good.

A linked account without a delivery still counts, so a real gap still shows. When candidates exist
but none counts, the basis is present with no account and no age (the line says *No transactions
delivered yet*, as before); with no candidate at all it stays empty.

## Where

- `TransactionService.accountsThatDeliver()`: one query.
- `FixedCostBasis.of(candidates, deliver, delivered)`: the one place for the "oldest delivery" loop
  that `FixedCostService`, `IncomeService` and `BudgetService` each had a copy of. Pure, tested
  without Spring (`FixedCostBasisTest`).
- Which candidates each service collects is unchanged.

## Consequence

`FreshnessService.firstStale` works from the basis's account ids, so a manual debt account with an
old typed balance no longer marks *Budgets* or the other two lines stale. This is intended.

## Changed assertions (hard rule 3, the spec changes the behaviour)

`FixedCostServiceTest.theAgeOfStillToComeIsTheOldestLatestDeliveryOfTheAccountsInvolved`,
`BudgetServiceTest.theAgeCoversThePrivateAccountsInUseAndTheBookkeepingAccountWhenThereIsOne`,
`IncomeServiceTest.aMonthWithNoSourcesAndNoIncomeShowsZeroTotals` and
`BudgetPagesTest.theAgeShowsAndTheFiguresAreMarkedStaleWhenAPrivateAccountIsStale` (the last was
not named in the spec: it asserted a stale mark from a manual account without a transaction).
