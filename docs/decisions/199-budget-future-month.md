# 199: a budget limit for a future month

Part of the M7 bundle #551. #119 stores a budget as rows "from this month on", so a row for a later month already means the right thing; only
the writing, the page and the forecast had assumed "current month only".

- **Service**: `BudgetService.set(category, limit, currency, from)`; `from` is this month or later and at most 24 months after it
  (`MONTH_PAST`, `MONTH_TOO_FAR` refuse, nothing is stored). The old `set` is this month. Same checks as before (amount, euro, business only,
  archived, the guarded statement). A month before this one is refused because an earlier month never changes (the rule of #119).
- **Taking it back**: `BudgetService.cancelPlanned(category, from)` deletes exactly the row of a month that has not begun, so the limit goes
  back to what applied before. It never deletes this month's or an earlier row (`MONTH_PAST`). This is the owner's own plan, so it is not
  a loss of entered data.
- **Page**: on the current month the change form and the add form get an *Applies from* choice (this month, or one of the next 24).
  *Planned limits* lists what is set for later months (a planned ending is listed as "budget ends"), each with *Take back*. A month that has
  not begun still shows nothing (its limit has no spending to show); only its notice text changed.
- **A category with only a planned limit** has no row this month, stays offered in the add form, and can be archived (the existing guard
  counts only a limit that applies this month); its planned limit then counts for nothing in the forecast.
- **Forecast**: a later month now uses the limit that applies *in that month* (`BudgetService.limitsIn`), not this month's limit. A category
  is averaged (#207) in every month in which it has no budget, so a category with a budget this month and a planned ending is averaged from
  then on, and one with a limit planned later is averaged until then. Nothing changes for an installation without planned limits (all earlier
  forecast tests pass unchanged).
- **Not changed**: notifications and the budgets overview read this month only; merge combines future rows like any row
  (`BudgetHistory.combine`); the data export already lists every row.
- **One difference for archived categories**: a later month used to repeat this month's rows, archived categories included. Now an archived category's
  limit counts for nothing in later months of the forecast (it is no longer offered). Archiving is refused while a limit applies this month, so
  this only concerns a planned limit of a category archived since.
