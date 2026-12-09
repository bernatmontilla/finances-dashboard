# #618: bank-synced transactions in the demo data folder

Left out of #187, which answered an empty list (its fixture rows had fixed dates and IBANs that would have merged counterparties). Test scope only.

- **`DemoBank.transactionsBody(today)`** builds the bank's answer for the everyday account: dates counted back from the clock, so the rows
  are recent on any day, and only names and IBANs of the demo set (`GYM_IBAN`, `PRIVATE_SAVINGS_IBAN`, the owner), each with its own
  `entry_reference`.
- **Three items**, chosen so that nothing else of the demo moves: a booked refund of 12.50 by Corner Grocery (a refund only lowers what the
  Groceries budget counts, so the budget is as near its limit as before on any day of the month), a pending gym day pass of 7.50 (the
  pending state on the transactions page; no fixed cost or reservation claims it), and a booked 50.00 to the owner's own savings account,
  which the dashboard recognises as a transfer by the IBAN (one side only: the savings account is not synced).
- **Reading the same answer twice stores nothing twice** (hard rule 10): the first sync of the link flow stores them; a second sync
  leaves the transactions as they were, which `DemoDataTest` checks. The pending item stays because every answer reports it.
- The Everyday account has three more rows after the link than before (`everydayTransactionsBeforeLink + 3`, which the demo test
  checked as "equal" while the answer was empty): the spec changes that data.
