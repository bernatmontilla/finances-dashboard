# 286: savings goals in the monthly review

- The notification half of the issue was already built (#321, #458, #460): a goal under water or past
  its date is sent once per episode, also after *Sync now*. Nothing was added for it.
- The monthly review gets a *Savings goals* section after the budgets, with the open goals of the accounts
  the wealth page counts (`GoalBlocks.forWealth`), the same rows and the same balance age and stale mark as
  the wealth page, so the two pages cannot disagree (hard rule 9).
- A goal's standing is worked out on read from the newest balance and is never stored, so the section shows
  where goals stand **now**, for every month; the intro says so. A past month does not get a past standing.
- The section is left out when there is no open goal, so a review of someone without goals does not grow.
- Goals stay shown only: they change no figure of the review.
