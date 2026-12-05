# 249: a longer history in the demo data

Part of the demo bundle #556 (left out of #121).

- **25 months, not 18.** The issue says a year and a half, to make the comparison with the year before visible. The yearly review (decision 121) compares only when the history starts
  in January of that year, and in January the latest reviewable year is the one that just ended, so the history must reach back 24 months at the latest; 18 months would show
  the line *the year before has data from <month> only*. `DemoData.HISTORY_MONTHS = 25` holds it on any day. (The balances of every account were already two years.)
- The monthly rows (rent, energy, telecom, gym, salary, insurance, the monthly saving and the business ones) run for all 25 months; the groceries of the months before the recent
  three are four a month, a tenth cheaper in the year before, and the energy advance was 75.00 in the year before (85.00 now), so the review has a change to show. The
  fixed costs keep their first due dates of two months back: their history before that is only rows.
- Changed with the spec, not loosened: `DemoDataTest` expected between 90 and 120 transactions ("about a hundred"); it now expects between 350 and 500. A new test checks that the oldest
  row is early enough and that the yearly review shows *Year before:* and not the "no full year before" lines.
- The older insurance premiums stay uncategorised on purpose: they are outside the inbox's start date and appear in *History clean-up*.
