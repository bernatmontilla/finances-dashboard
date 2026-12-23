# 296: private expenses to own IBANs are transfers, the rest is also income from the business

The private-expenses source gained the optional `counterparty_iban` (contract version 1; the contract text is in PR #297). The dashboard uses it to tell two kinds of expense apart, as the owner decided on 1 Dec 2026.

## What was decided

- **Transfer side: the existing `is_transfer` flag, no new flag.** `TransferService.recognise()` now also reads the bookkeeping account. A bookkeeping row is a one-sided transfer (`is_transfer = 1`, `transfer_with` null) when its compacted `coalesce(clean_counterparty_iban, counterparty_iban)` is the IBAN of any account (archived and shared ones included) or an entry of `own_iban` of either scope, whatever its sign and scope: a refund from an own business IBAN is a transfer too. Amount 0 never is. Reclassification follows the existing triggers (`OwnIbanService`, `recogniseAfterChange`), so no new trigger exists.
- **A bookkeeping row is never paired.** `row()` builds it as `foreign`, `pairable()` refuses it explicitly, and the "others" pass of `recognise()` skips it. Without this a private incoming bank row of the same amount and no IBAN could pair with an expense and stop being income. The hand actions, `candidates()`, `proposals()` (`NO_EVIDENCE`) and `stored()` still refuse or leave out bookkeeping rows.
- **Income side: one stored, built-in irregular source** "Paid by the business": `income_source.builtin = 'business_paid'` (V30, unique index, CHECK on the value). It is a stored row because the delete guard and the expected amounts (forecast) need an id. The name is the constant `IncomeService.BUSINESS_PAID_NAME`, like `AccountService.BOOKKEEPING_ACCOUNT_NAME`; a test keeps the migration's literal equal to it. The view learns that a source is built in from `IncomeSource.builtIn()`, never from the name.
- **What it received** is a second query in `IncomeService.month` (`paidByTheBusiness`): the bookkeeping rows booked in the month with `is_transfer = 0`, `status = 'booked'`, `no_longer_reported_at is null`, amount negated (a purchase is positive, a refund negative). By booking month only: the expenses carry no "meant for" month and the neighbouring-month rule of #118 exists for hand links, which this source refuses. Nothing is added when the source does not exist, so the #170 tests that call `deliverFromBookkeeping` directly are unchanged. `INCOMING_ROWS`, `countedForASource`, `countedAsIncome` and `candidate()` still read bank rows only, so `SpendingService` keeps counting the expenses as spending, and each side counts an expense once (decision 120).
- **Refusals:** `update` and `link` on the built-in source give `BUILT_IN`; `remove` gives `HAS_EXPENSES` while the bookkeeping account holds any transaction (a transfer included, since an own IBAN removed later turns it back into income). Removing it with no expenses is allowed; the next fetch that stores expenses creates it again. Expected amounts work as on any irregular source.
- **Age (hard rule 9):** `IncomeService.basis()` adds the bookkeeping account when the built-in source exists, and `IncomeController` uses `BudgetViews.staleOf`, so a stale private-expenses source marks the received figure stale.
- **Creating it:** `PrivateExpensesService.record()` calls `ensureBusinessPaidSource()` in the same transaction as the delivery, when the account then holds a transaction; V30 inserts it for an installation that already holds expenses, so an upgrade or an older-backup restore shows the income side at once. V30 only adds.
- **After a stored fetch**, `run()` calls `TransferService.recogniseAfterChange()` (its own try) before `categoriseNew()`, so a transfer is never offered a category. A category, note or split the owner set stays when an expense turns into a transfer and shows again when it stops being one (#96).

## Assumptions and limits

- "The savings rate is unchanged" means the savings amount: the share is savings x 100 / income, so the larger income changes the percentage slightly.
- Expenses stored earlier than the daily 90-day window get their IBAN only after *Fetch everything* (contract, *Request*); until then they count as purchases.
- The built-in source is not in the data export as such (no `builtin` column in `income_sources.csv`); it is exported as an ordinary irregular source.
- The demo data (`src/test/java/finances/dev`) has no company-card purchase or own-IBAN expense yet.

## Tests

The classes the issue names, plus two new ones: `BusinessPaidIncomeTest` (monthly and yearly review, removed expense, headline and balances unchanged; one fixture of its own, because `MonthlyReviewServiceTest` and `YearlyReviewServiceTest` build one shared year that tests only read) and `MigrationV30Test`. One existing assertion was changed because the spec changes that behaviour: `OwnIbanServiceTest.aPendingRowAndARowOfTheBookkeepingAccountAreNeverTransfers` (renamed) now expects a bookkeeping row that names an own-IBAN entry to be a one-sided transfer. `NewestMigration` moves the pinned version by itself.

## Forecast

The forecast reads "Paid by the business" through `IncomeService.month` like any other irregular source, as the issue asks ("the forecast use it like any other income source"). An expected amount for it raises the projected private balance on the last day of that month. This is deliberate: the business-paid purchases are also counted as spending (budget events), so the two offset each other. A forecast that wanted only money that reaches a private account would skip `IncomeSource.builtIn()` in `ForecastService.incomeEvents`; the owner can ask for that as a follow-up.

## Edit page

`GET /income/{id}/edit` of the built-in source redirects to `/income` (there is nothing to edit and no remove button to offer).

## Paid back to the business (owner decision, 1 Dec 2026)

"Paid by the business" is the counted private expenses minus what the owner paid back, per booking month. A paying-back is an outgoing booked row (amount below zero, not marked removed) of a private, non-bookkeeping account whose counterparty IBAN (clean one first) is an own IBAN of scope *business*: an account's IBAN, or an entry of the own-IBAN list that no private account also has (an account's IBAN wins, as in `TransferService`). It is added in `IncomeService.paidByTheBusiness` as a negative `Received` row of the owner's private account, so the one calculation still serves the income page, both reviews and the forecast. It is a transfer already (no spending changes), so a repaid company-card purchase of 100.00 gives 0.00 income and keeps 100.00 spending. It counts for its booking month only, like the expenses. The own-IBAN entry or account is read live, so adding or removing it changes the income at once. A row the owner marked "not a transfer" is spending and no longer lowers the income (changed by `code-review-2026-12-bugs.md`; before, it did both). Tests: `BusinessPaidIncomeTest` (the repaid purchase; a transfer to a private own IBAN, to a stranger, or booked in another month is not paid back).
