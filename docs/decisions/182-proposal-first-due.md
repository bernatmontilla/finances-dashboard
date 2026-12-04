# 182: A confirmed proposal starts at its oldest charge

Owner decision of planning round 5 (`plan-round-5.md`, point 10): the add form filled in from a proposal offers the **oldest**
charge's booking date as the first due date, so the back-fill of #69 links the whole run instead of only the newest charge.

- `FixedCostProposalService.store` writes `fixed_cost_proposal.first_due` as the booking date of the run's oldest charge; `latest_booked`
  stays the newest charge's date (the age shown on the row, hard rule 9). No migration: a stored proposal is derived data and is rewritten
  by the next `detect()` (start-up, daily run, after a sync), ids kept by `group_key`.
- The form is only a value the owner can still change; posting it is the unchanged `create`, so nothing the owner entered is touched.
- The run is at most the charges that join under the matching window and tolerance (`RepeatingCharges`), so every charge from the oldest
  one on is one that `matchPayments` accepts.
- Test changes (spec changes the behaviour, hard rule 3): the expected `firstDue` of a proposal and of the prefilled form is now the oldest
  charge's date, and the confirmation test posts it and expects every charge of the run linked (three, not one).
