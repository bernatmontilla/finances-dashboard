# 664: demo data with a fixed cost marked as a transfer by hand

Bundle #695. Test scope only (`src/test/java/finances/dev`), not in the jar.

- "Savings jar", 50.00 a month, private, no counterparty and no IBAN: only the hand mark makes it a transfer, which is the case the
  mark exists for (the account it goes to has no IBAN here).
- First due three days from today, so it is still to come and never overdue, on any day of the month.
- `DemoDataTest` checks that the fixed costs page shows it with the Transfer word.
