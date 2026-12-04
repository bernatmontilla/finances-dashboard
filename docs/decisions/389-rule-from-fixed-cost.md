# 389: Make a rule from a fixed cost

Owner decision of planning round 5 (`plan-round-5.md`, point 9): no new mechanism that categorises a fixed cost's matched transactions
from the fixed cost's category. Rules stay the one way categories are set.

- A fixed cost with a category has the link *Make a rule from this* in its menu. It opens `/rules/new?fixedCost=<id>`: the ordinary
  rule form, filled in with the fixed cost's counterparty name, IBAN, scope and category, direction *out*. The account stays *Any*, so
  the rule also catches the charges booked on another account.
- Nothing is stored until the owner saves the form, and saving is the unchanged `POST /rules`, so the breadth guard, the preview and
  *Apply rules* of #88 apply as for every rule. A fixed cost that does not exist (or was removed) gives the empty form.
- No migration, no change to matching, to `FixedCostService` or to any figure. `fixed_cost.category_id` is still written only by the
  owner's save of the fixed cost (#194).
