# 567: a proposal IBAN and an overdue committed fixed cost in the demo data

Part of the demo bundle #556. The start-up race of the same issue is #573, fixed by #574 (`DemoApplication` passes `--finances.start-up-catch-up.enabled=false`); only the data is here.

- **A proposal with a counterparty IBAN.** The only proposal, *Example Gym*, had none. Its rows now carry `DemoData.GYM_IBAN`, `NL25SHOP0000000104`, which no fixed cost owns (the issue asks for
  an IBAN other than 101 and 102; the third of the table, 103, is the Telecom fixed cost's). The three IBANs of `AGENTS.md` are all taken, so a fourth, in the same pattern (`SHOP`, a running number), is
  added to `DemoData.IBANS`; the table of `AGENTS.md` is left as it is (the lead owns it), as for the own IBAN of #235.
- **An overdue committed fixed cost.** *Meal box*, 24.00 a month in *Eating out* (a budgeted category), first due on the first of this month, no counterparty (so no payment can be matched
  to it and nothing flags it). The budgets page counts it as committed and overdue once its date has passed. On the first day of a month its date is today, which is not overdue yet,
  so the test checks the overdue line only on the other days (`assumeTrue`); every other check of the test runs on any day.
- A test helper changed, no assertion loosened: the guard over the counterparty names of the fixed costs now skips a fixed cost with no counterparty (the new one has none).
