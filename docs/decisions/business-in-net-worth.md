# How the business counts in net worth

Net worth counted a business current account at its full balance (decision 265), so it included money that is owed as tax, and nothing of a
business whose accounts are not in the app. Now the owner chooses, in *Settings, Bank and sources*:

| Choice (`appearance.net_worth_business`) | What counts |
|---|---|
| `available` (default) | **Business available**, instead of the business current and savings accounts. Business investment and debt accounts still count |
| `accounts` | the full balance of every business account, as before |
| `none` | nothing of the business, debts and investments included |

- **Why a choice.** When a business and its owner are the same in law, what is left after taxes is the owner's. The money of a separate company
  is the company's. The app cannot know which it is.
- **Why this default.** It is the figure the product already uses for the business, and it is the lower one: tax money is not wealth. An installation
  with an after-tax source sees its net worth change after the update; the page says in one line how the business counts, with a link to change it.
- **Without an after-tax source** `available` counts the full balances, as before: there is no Business available then, and nothing changes for that
  installation. With a source that has not answered yet there is no net worth, and the page says why: unknown is never zero.
- **The same number as the headline** (`HeadlineService.business()`), so the open business reservations are off it. It is not calculated again.
- **Never twice.** The contract says the after-tax amount starts from the business balance and does not say which accounts are in it. Money set aside for
  taxes often sits in a business savings account, so both the current and the savings accounts are replaced. If the source leaves savings out, net worth is
  too low rather than too high. Each replaced account says on the wealth page that it is not counted, and `accounts` is the way out.
- **Age and stale** follow what counts: the date and the stale reason of Business available join those of the accounts; an account that is not counted
  adds neither.
- **The chart** counts Business available from its first known day (`business_available_day`, with today's own figure for today). Before
  that day it was not recorded, so the line keeps counting the balances of the replaced accounts, as it did until now: starting the line at the recording
  would take years of net worth away. The line can jump on that day, so a sentence under the chart names the day and says why. In the rules this is
  `NetWorth.Line.since` for Business available and the same day as `until` for the accounts it replaces, so no day counts both. Archived business
  accounts follow the same choice. A replaced account in use that has no balance before that day makes the business unknown before it, so the line then
  starts on that day; with no business account here at all the line keeps its past and the sentence says that the business is not in it. With `none` the business is out of the whole line.
- The investment and debt cards cover all accounts whatever the choice: they are about those accounts, not about net worth.
- Migration V70 adds the column. An older backup restores with the default. The data export has it as the last column of `appearance.csv`.

No existing assertion was loosened: `DataExportTest` lists the new last column.
