# 285: Savings goals on the wealth page

The wealth page (`/wealth`) has a *Savings goals* section between the parts per scope and the accounts.

- **Which goals.** The open goals (active, paused) of accounts that are not archived, which are the accounts the page counts (decision 265).
  Reached goals are history and stay on `/goals`; so do the goals of an archived account.
- **Same goals, same age.** `GoalsController.block` moved unchanged into `GoalBlocks`, so `/goals` and `/wealth` give a goal the same balance
  date and stale mark (hard rule 9). `GoalBlocks.forWealth()` only filters and calls it.
- **Compact.** Per account: name (link), "progress as of" with the stale mark, the under-water line, then each goal through the existing
  `goalRow` fragment. No reached history, no assigned/unassigned lines and no edit links; one link to `/goals` manages them.
- **No figure changes.** Nothing in `NetWorth` or `NetWorthService` reads goals; a test compares the page above and below the section
  byte for byte with and without goals.
- Left out: a total of goal progress (#331), goals in reviews and notifications (#286), goals of archived accounts (#328).
