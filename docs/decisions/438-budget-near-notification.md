# 438: a notification when a budget is close to its limit

Part of the M7 notifications bundle (#546). The owner decided in planning round 5 (`plan-round-5.md`, comment on #438): a budget near its limit
notifies, by the overview's existing *near* rule, with its own switch, once per budget per month. `docs/product/PRODUCT.md` *Notifications* has the
line. The passed kind is `320-money-warning-notifications.md`.

## What was built

- **Kind** `BUDGET_NEAR` (`budget_near`), switchable on its own (Settings lists it by itself), once per event, priority 3 (the passed message
  keeps 4).
- **Rule: `BudgetProgress.near()`**, read from the budgets of this month through `BudgetService.month` like the passed kind, never worked out again.
  `near` is by definition not over (spent plus fixed costs still to come at least `finances.budgets.near-percent` of the limit, 80 by default, and
  not above the limit), so a budget that is over sends the passed message and no near message. A budget that was near earlier and passed later
  sends both, once each: they are two events with two switches. Archived categories are left out.
- **Once per budget and month, no stored state.** Subject `budget_near:<categoryId>:<yyyy-MM>`. A budget that leaves *near* (a refund, a raised
  limit) and comes back in the same month is not announced again; the next month is a new event.
- **Where.** `MoneyWarningNotifier` has a step `budgets-near` after `budgets`, tried on its own; `MoneyWarningFacts.nearBudgets()` reads the rows.
- **Text.** Off: the title *Budget {label} is close to its limit* (the owner's own label, as typed) and one line that points to the budgets page; no
  amount. On: also what is left of the limit and the limit (*There is €50.00 left of the limit of €1,000.00.*). **Stale (issue #463, hard rule 9):** a
  budget whose figures rest on a stale account gets no amount even with the switch on, and the usual sentence that the figures may be out of date.
  The subject does not change with it, so a figure turning fresh later does not send it again.

## Contracts (hard rule 4, all additive)

No migration, export or backup change: a kind with no stored switch is on, and the subject goes into `notification_sent` like the others.
Tests changed with the spec, not loosened: the list of switchable kinds in `NotificationServiceTest`, the stale-kind list in `NotificationPrivacyTest`,
and the "every kind shown and unticked" post of `NotificationSettingsPagesTest`.

## Left out

Nothing. A check after "Sync now" or at start-up stays with #413 as for the other money warnings.
