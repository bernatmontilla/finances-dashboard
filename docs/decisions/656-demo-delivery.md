# #656: the demo's debt accounts have a delivery

**Cause.** The blocks that rest on transactions (fixed costs still to come, budgets, income, the forecast item) date themselves by the
oldest `transactions_delivered_at` of the private accounts in use (`FixedCostService.basis`, `BudgetService.basis`,
`IncomeService.basis`). They read the same record as the accounts page, so the overview reads the right source. The demo's two manual
debt accounts (loan, student loan) never had a delivery, so the oldest one was "none" and the line said *No transactions delivered yet*
beside 19+ transactions.

**Decision.** Test scope only (`src/test/java/finances/dev/DemoData.java`): the demo delivers an empty list to both debt accounts, which
sets their delivery date and stores nothing else. No change to the app. `DemoDataTest` checks that no account in use of the demo lacks a
delivery and that the overview no longer says that none arrived.

**Not changed.** A real installation with a manual debt account that never receives transactions shows the same honest line, because
that account really never had a delivery. Whether such an account should count in the basis is a product question, filed apart.
