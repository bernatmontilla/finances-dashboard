# 492: business fixed costs from the tool in the data export zip

Left out of #175. Round 6: new files at the end of the export only.

- One file, `business_fixed_costs.csv`, entry 50, after the three income files of #528 (the first 49 entries are unchanged, the contract stays at version 1). Read
  inside the one snapshot of #217 through `BusinessFixedCostsService.costs()` and `appliedAsOf()`, never raw SQL in `finances.backup`.
- What is exported is what is stored: the list of the newest valid answer, no worked-out figure (the monthly and yearly totals are not columns, as in #163).
- **Every row has `as_of`** (the answer's moment) because these are amounts from a source (hard rule 9). The file is not the owner's: the
  owner's own business fixed costs stay in `fixed_costs.csv` and the two are never merged, as on the page.
- **`source_ref`, not `id`.** The tool's identifier is free text (up to 100 characters), and a column named `id` or ending in `_id` is written unguarded as a
  number. A tool id that starts with `=` would be a formula in a spreadsheet, so the column has another name and goes through the formula guard.
  Rows are ordered by it (the files with no numeric `id` are ordered by their key, #212).
- `next_due` is a date and is written as it is, like the other dates.
- No stored list (no valid answer yet, or the source is not configured): the file is there with its header line only. A valid empty answer empties the
  stored list (#175), so the file is empty too.
- Not exported: the fetch records (`business_fixed_costs_fetch`): they say how a fetch went, not what the owner or the tool holds, and they are pruned to 100.
- Four tests that pin the position "Nth to last" and the length of the zip move again, as `docs/gotchas.md` says a new file does.
