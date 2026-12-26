# Budgets and savings goals that need little upkeep

Budgets (#119) and savings goals (#126) existed, but starting with them meant working out an amount per category, and several goals on one account meant
raising a share by hand after every deposit. The owner asked for both, with as little work as possible; there is no issue for it. No migration and no new
stored figure: everything here is worked out when read.

## Budgets

- **`/budgets/suggested`** proposes a limit per private category without a budget (`finances.money.SuggestedLimits`). The usual month is the one of the monthly
  review: the average of the whole months before this one, twelve at most, bills included, because a budget counts bills as well.
- **Left out**: a category of which at least half is bills (a limit changes nothing about a rent; the page names them) and one with less than 10.00 of
  everyday spending a month. **Not ticked**: a category with everyday spending in fewer than half of the months.
- **The aim** (as usual, 10% less, 20% less) lowers the everyday part only. The limit is rounded up: whole euros below 50.00, 5.00 below 200.00, 10.00
  from there. These numbers are a choice, not a measurement.
- **Months that may miss payments** (an account that starts late, a delivery before the end of last month) are named above the list, by the rule of the runway
  (`MonthlyReviewService.averageGaps`): they make a suggestion too low.
- **Saving is all or nothing** (`BudgetService.start`), and a category that got a limit since the page was opened keeps it (hard rule 10).
- **The page of a category** (`/spending`) shows its budget of that month, or the link to set one. That is where the question "is this too much" comes up, and
  the *Budgets* tab is hidden until there is a budget (#846). The monthly review of the running month links to the suggestions when there is no budget.

## Savings goals

- **Several goals without a share may be on one account.** Before, a goal without a share had to be the only open one. Now they are filled one after the
  other from what the fixed shares leave (`Saving.fill`): the earliest date first, then no date, then the oldest goal; a paused goal last. Each is filled up to its
  target, and what is over belongs to no goal. The reasons `WHOLE_BALANCE_NOT_ALONE` and `OTHER_GOAL_HAS_WHOLE_BALANCE` are gone.
- **A goal that is alone still holds the whole balance**, also above its target, as before.
- **A fixed share works as before**: it is kept when the balance falls, and only a share can be under water.
- **The pace** (`Saving.pace`): the growth of the balance since the last one of six months ago or earlier (or since the first one, at least 60 days), per
  month of average length. A goal is reached when what it and the goals before it still need has been saved, and what the balance is short of the fixed shares, counted from the day of the balance. Said only for a savings
  account in use and a goal without a share: the value of an investment moves with the market, and a share does not grow with the balance. The sentence
  names the pace and since when, because it is an estimate. Interest and one large deposit count as growth. With an old balance
  the month can have passed already; then it is this month, next to the out-of-date sign.
- **Today** has a card with at most two goals per account that are still being filled, with the date of the balance and the out-of-date sign (hard rule
  9). It is there only with an open goal.
- **The export** is unchanged: `share` was empty for a goal without a share already.

**Not chosen.** Dividing a balance in proportion over the goals: every deposit would move every goal a little and none would be finished. Storing what each
goal got: it would have to be kept right by hand after a withdrawal. One budget for all everyday spending together: *Today* already compares that with the usual.
