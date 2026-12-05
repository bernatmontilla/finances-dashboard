# 597: M7 review follow-ups

Four non-blocking findings from the reviews of #587 and #570, one commit each.

1. **Archived account, delivery age.** `SplitReviewController` builds the "Transactions delivered" list from the active
   and the archived accounts (`accounts.list(false)` plus `accounts.list(true)`; `list(true)` is the archived ones only,
   not every account). A flagged split on an archived account shows its amount, so it shows its age (hard rule 9).
2. **Split counts.** `CategoryService.splitsNeedingReview` and `splitReviewCount` add
   `t.no_longer_reported_at is null`, the rule `TransactionService.splitMismatches` already had, so the overview count,
   the list and the private-expenses status agree. A removed row is kept, never counted.
3. **Gross/reserved chart.** A local day with a stored value but without a gross balance (or without reserved lines)
   ends a run. `AfterTaxService.grossSeries` / `reservedSeries` draw each run on its own; a run before such a day stops on
   its own last day instead of being carried over the gap by `limitDays`. A stretch with no stored value at all keeps the
   old rule (carried for `limitDays`, then a break), as the chart of the available amount does.
   A stored day without the figure *after* the last run also ends it there (the line is not carried to today over it). `dailyGross` and
   `dailyReserved` still return the flat lists (used for "is there anything" and "is it enough").
   `BalanceSeries` is unchanged.
4. **Fixed cost and link.** `DebtService.createFixedCostAndLink` runs the create and the link in one `@Transactional`
   method, so a failing link rolls the new fixed cost back. The controller still checks `fixedCostOffer` first, so the
   owner gets the refusal before anything is stored. The create is passed as a `Supplier` so no service constructor
   changes. The test makes the link insert fail with a temporary trigger; the unit tests build services without Spring
   proxies, so a page test is where the transaction is real.

No migration, no contract change.
