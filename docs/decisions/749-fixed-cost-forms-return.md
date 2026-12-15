# 749: the fixed cost forms return to the cost's page

Edit and *Choose the payment* are linked only from a fixed cost's own page (`/fixed-costs/{id}`, #727), so saving, the back link and *Cancel* go back to that page without a `from` field. A refusal that cannot show the form (a paused cost's picker) is shown on the cost's page, as `act` does for `from=page`.

Unchanged on purpose: the new-cost form returns to the list; *Remove* returns to the list (the page is gone); the bulk categories page (`/fixed-costs/categories`) is linked only from the list and returns to it. A per-cost category step is #784. No route, field, figure or message key changed.
