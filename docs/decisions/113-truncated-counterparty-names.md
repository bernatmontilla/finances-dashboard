# 113: repair counterparty names that arrive cut off

Follows #81 (clean counterparty). Some banks deliver a name cut off, for example `Example Gy` on one payment and `Example Gym` on
another, both with the same counterparty IBAN. The owner decided the design on the issue (all eight questions as suggested).

## Decisions

- **Where**: only `clean_counterparty`. Every delivered field, `clean_counterparty_iban`, `clean_description`, `clean_pattern` and
  `clean_version` stay as they are, and "As delivered" shows the cut-off name (`TransactionViews.hasDelivered()`). Rules, fixed costs,
  income, search, the close page and the CSV export read the repaired name through the clean layer.
- **When a name is cut off**: it is a strict prefix, ignoring case and spacing (`TransactionService.normalise`), of a longer name seen
  on another row with the same compacted counterparty IBAN (the clean one once derived, else the delivered one). Any own account counts
  as evidence, private or business. A row without an IBAN is neither repaired nor evidence.
- **Two different longer names** for one IBAN: the name is left as it is. A chain of prefixes (`Example G`, `Example Gy`, `Example Gym`)
  is one name cut at several lengths and resolves to the longest. The text written is that of the newest row carrying it (booking date,
  then id).
- **Evidence is each row's name before any repair**: `CleanText.derive` is computed again in Java, never read from `clean_counterparty`.
  A repair therefore never feeds itself, and a delivered `Example Gym via Example Pay` does not turn another row's `Example Gym` back
  into the processor name (#81 strips it on purpose).
- **When it runs**: at the end of `CleaningService.rederive()`, which every sync, import and start-up already calls right before
  `categoriseNew()`. A `clean_*` value may change when new data arrives; a repaired row whose evidence is gone (the pending row was
  removed, a second longer name arrived, `CleanText.VERSION` rose) goes back to its own name at the next pass. Only rows at the current
  `CleanText.VERSION` are repaired.
- **How it writes**: one read ordered by IBAN (one group in memory), then batches of 500 rows, each in a short transaction that starts
  with a write. Each update is bound to the clean name and delivered text the row was read with, so a delivery, a re-derive or a restore
  in between leaves the row alone. Nothing is logged but a count (hard rule 11).
- **No migration, no marker column**: the own name of a row can always be derived again by the pure `CleanText.derive`.

## Side effects, accepted by the owner

- A fixed-cost proposal that is keyed on a name gets a new id when the name changes at the next `detect()`; proposals are derived data.
- A rule on the **long** name may now also categorise older rows. Only rule-set categories, and only rows that show no category yet: the
  update sets `rules_checked = 0` on a repaired row that has no `rule_category_id`, no hand choice (`transaction_category`) and no split,
  and the `categoriseNew()` that follows looks at it with the current rules. A row that already shows a category by rule, hand or split
  is not looked at again ("a changed rule changes no existing row", #88, still holds for those).
  *Replaced by #143 for a row that shows a category by rule: it is looked at again too (`docs/decisions/143-rerun-rules-on-changed-fields.md`).*
- A rule that matches only the short name keeps matching rows that still carry the short name and no longer matches repaired ones.
- Owner entries (hand choices, notes, rules, splits, fixed costs, rejections, reservations) are never written (hard rule 10).

## Left out

Merging counterparties by hand (#200), filling a missing name (#201), a "name completed" mark (#202), the private-expenses path
(#203), a demo-data row (#204).
