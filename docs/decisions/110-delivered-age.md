# 110: age phrase for "Transactions delivered"

The `delivered` and `fixedBasis` fragments get the short tappable age phrase that #78 gave balances.

- The phrase names what it dates, because "(3 days ago)" beside a balance would read as the balance's age:
  `Transactions (today)` (`transactions.delivered.short`) and `Matched against transactions (today)`
  (`fixedcosts.basis.short`). The age phrase is the existing `age.*` message, nested as in the `stale` fragment.
- The date ("Transactions delivered <date>") and, for fixed costs, the sentence that says the figure is only as
  current as the latest delivery, open on tap or hover inside `details.age`.
- The stale mark stays outside the details, visible beside the phrase (hard rule 9).
- Never delivered stays plain text: a missing delivery is a warning, not an age to tuck away. In `fixedBasis` the
  full `fixedcosts.basis` sentence stays visible in that case.
- No star or fetched note: a delivery time is always our own fetch time.
- No Java change; the existing messages are unchanged. The wording is an assumption the owner can change in the PR.
