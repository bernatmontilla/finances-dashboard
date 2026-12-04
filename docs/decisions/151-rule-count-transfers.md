# 151: a rule's set-by count leaves transfers out

## What was decided

- `CategoryService.setBy(ruleId)` counts only rows with `is_transfer = 0`. A transfer between own accounts has no category (decision 96),
  so the rule never set one on it, although its rule columns (`rule_id`, `rule_category_id`) stay filled.
- Only the counting changes: no migration, no write path, no text. The count is read each time, so a row marked *Not a transfer* counts
  again at once.
- A row where the rule matched but the owner's hand choice wins still counts, as before.
- The one caller is the delete confirmation of a rule (`/rules/{id}/delete`).
- `deleteRule`'s return value (rows it cleared) is intentionally unchanged; its only caller ignores it.

## Left for later

- `CategoryService.usage(...).byRule()` (categories page, merge page) also counts transfers: #507.
