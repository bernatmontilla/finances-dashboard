# 751: Budgets page in the Plan-page pattern

The budgets page follows *A Plan page* (`docs/product/DESIGN.md`), as Fixed costs (#727) and Reserved (#747) do.

- **The add form is its own page**, `GET /budgets/new`, not an inline fold opened by a filled button. Fixed costs and Reserved already work this way, and round 9 allowed adding URLs. The form posts to the same `POST /budgets`; field names and ids are unchanged.
- **The button** (*Add a budget*, the only filled button) shows where the inline form showed before: the current month with a category left to give a budget. With none left, `/budgets/new` answers 200 with the sentence and no form.
- **A refused add** shows the form page again with status 400, the typed category, amount and month, and the field named in the error. The optional *Applies from* field is folded and opens when it has a value or is the refused field. A refused row change, planned removal or remove still shows `/budgets`, as before.
- **Row actions stay on the list** (*Change limit*, *Remove budget*): a page per budget is a separate owner choice (#801), as for reservations.
- **No summary card, no decision section**: budgets have no single total, and M11 never adds a figure.
- **One Details fold** at the end replaces the three `?` helps; each text still appears once. Redirects, anchors (`budget-{id}`, `#planned`) and figures are unchanged.
- **Tests changed on purpose** (the form moved): the journey, the planned-limit-from-add-form test, the three "no `budget-add`" checks, the category-options test (reads `/budgets/new`), and the folded-forms test.
