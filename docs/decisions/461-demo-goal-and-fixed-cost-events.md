# 461: goal and fixed-cost notification events in the demo data

Part of the demo bundle #556. The notifications of #321 (and #458) need data a fresh demo did not have, and nothing ran the check, so `scripts/dev/demo.sh` showed none.

- **Price change:** the newest Energy advance payment is 99.00 where the fixed cost stores 85.00 (`build()`); the fixed costs page flags it and the check sends it.
- **Missing charge:** a new confirmed fixed cost *Contents insurance*, 15.00 a month to Example Insurance on the everyday account, due ten days back. No such charge exists in the
  rows (the premiums of the demo are 22 days back, outside its window of seven days). It has an account on purpose: "did not arrive" is only known for an account
  that has had deliveries, and the two manual accounts never have. Its `created_at` is written straight to the table (as the goal date already is): what closed before a
  fixed cost was entered is not flagged, and the demo enters everything now.
- **Under water:** a goal *Car repairs* on the savings account. The service refuses a share above the balance, so it is added at 11,000.00 and raised to 12,000.00 in the table
  (a balance that fell since the share was set). The account then holds 13,100.00 of shares for 12,500.00. Under water is a property of the account, so the check
  sends one message for each open goal on it (three).
- **The check:** `DemoData.fill()` calls `FixedCostGoalNotifier.check()`, the call the daily run makes, before the digest of #467. The existing *Pension top-up* (target date passed,
  not met) also sends its goal-past-date message (#458); that was already in the data.
- Changed with the spec, not loosened: `DemoDataTest`'s list of sent messages grows from two to eight; the transaction-count bound is untouched here.
