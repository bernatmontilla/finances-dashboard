# 182: A confirmed proposal starts at its oldest charge

Owner decision of planning round 5 (`plan-round-5.md`, point 10): the add form filled in from a proposal offers the **oldest**
charge's booking date as the first due date, so the back-fill of #69 links the whole run instead of only the newest charge.

- `FixedCostProposalService.store` writes `fixed_cost_proposal.first_due` as `RepeatingCharges.Run.firstDue()`: the booking date of the oldest
  charge from which every newer charge still matches the schedule counted from it (within `MATCH_DAYS`, never chained), else the newest
  charge's date. The review found that the plain oldest charge can leave the current month unmatched when the booking day drifts
  (03-03, 04-09, 05-15 would expect May on 05-03), which would count a paid cost as committed again. `latest_booked`
  stays the newest charge's date (the age shown on the row, hard rule 9). No migration: a stored proposal is derived data and is rewritten
  by the next `detect()` (start-up, daily run, after a sync), ids kept by `group_key`.
- The form is only a value the owner can still change; posting it is the unchanged `create`, so nothing the owner entered is touched.
- Each charge of the run joins under the matching window and tolerance of the one before it (`RepeatingCharges`); matching then counts
  from the oldest date (`ChargeSchedule`, never chained). A run whose booking day drifts therefore starts at a later charge
  (`firstDue()`), so the back-fill links fewer than the whole run but always the newest charge; the owner can still edit the date in the form.
- The usual day of the month now comes from the oldest charge, not the newest.
- Test changes (spec changes the behaviour, hard rule 3): the expected `firstDue` of a proposal and of the prefilled form is now the oldest
  charge's date, and the confirmation test posts it and expects every charge of the run linked (three, not one).
- Hard rule 4: the data export's `fixed_cost_proposals.csv` keeps its columns and format; only what `first_due` means changed (the
  contract line says so).
