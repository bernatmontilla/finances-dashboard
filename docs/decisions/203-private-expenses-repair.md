# #203 Repair cut-off names after the private-expenses fetch

Part of the M7 bundle #548. Left out of #113. The question was whether it matters; it does not
enough to add a call, so nothing is added to the fetch.

- **What happens today.** An expense of the bookkeeping tool is stored through
  `TransactionService.deliverFromBookkeeping`, which derives its clean fields like any delivery. The
  repair (`CleaningService.repairTruncated`, and the fill of #201) is not called after that fetch.
  But the repair reads **every** row that has an IBAN, whatever its account or source, and it runs
  with each daily bank sync, each CSV import, each restore and at start-up (`rederive()`). So an
  expense with an IBAN is repaired at the next of those: a delay of at most about a day, not a
  miss. `CleaningServiceTest.anExpenseOfTheBookkeepingTool…` shows it.
- **Why not call it after the fetch anyway.** The IBAN is optional in the contract
  (`docs/contracts/private-expenses-source.md`) and the names come from the owner's own bookkeeping,
  not from a bank that cuts them off; a cut-off name there needs the same IBAN on bank rows with the
  whole name. The call would need `CleaningService` in `PrivateExpensesService` (a constructor used
  by three test harnesses) and would scan every IBAN row after each fetch for a delay of hours.
- If a source ever delivers cut-off names with an IBAN, this is the place to add
  `cleaning.rederive()` after `transfers.recogniseAfterChange()`, in its own try like the others.
