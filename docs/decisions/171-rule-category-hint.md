# 171: a rule condition on the bookkeeping `category_hint`

Follow-up of #117 (decision `117-private-expenses.md`, first item of *Left out*). Release: minor.

## What changed

A category rule has one more optional condition, `category_hint`: the tool's own category on a private
expense from the bookkeeping tool. The owner writes *counterparty contains "Corner Grocery" and hint
is "groceries" → Groceries*. The hint never sets a category by itself.

## Decisions

- **A hint comes with another condition.** `validate` keeps `NO_MATCH_FIELD` when counterparty, IBAN and
  words are all empty, so the V15 CHECK of `category_rule` stays as it is and no schema text is edited by
  hand. This is option B of the open question on #547/#578; a hint-only rule is filed as a separate issue
  that needs the owner's decision (a second schema-text edit).
- **Matching is equality, not "contains".** The rule's hint is stored folded (`RuleMatcher.fold`) and must
  equal the folded hint of the row. A hint is a label of the tool: "food" must not match "pet food". A row
  without a hint (bank, CSV, manual, or a bookkeeping row without one) never matches a rule with a hint.
- **The hint is read from `transactions.raw`, not from a new column.** Decision 117 already keeps the
  expense object there as JSON. `TransactionService.HINT_NOW` is
  `case when t.source = 'bookkeeping' and json_valid(t.raw) then json_extract(t.raw, '$.category_hint') end`: the `case` keeps
  `json_extract` off the `raw` of CSV and bank rows, which need not be JSON. One source of truth, no
  back-fill. (The earlier intake note proposed a `transactions.category_hint` column; it was not needed.)
- **A changed hint re-runs the rules** (#143): `storeOne` also compares the hint of the new `raw` with the
  stored one, under the same `RULES_MAY_RESET_WHERE`, so a hand choice is never replaced and a "no
  category" row is not set back. The hint is a sixth value of `READ_VALUES_UNCHANGED`, so the write of
  `categoriseNew()` stays bound to what it read (#273).
- **Old constructors stay** (`RuleInput` with seven arguments, `CategoryRule` with ten, `RuleMatcher.Subject`
  with six, `RuleForm` with seven), so every existing call and assertion is unchanged.
- **Logging:** no hint text is logged or put in an error message (hard rule 11).

## Backwards compatibility (hard rule 4)

- Migration `V50__rule_category_hint.sql` only adds a nullable column; V49 and older backups restore and
  are brought up to V50. The newest migration is still an SQL one (`BackupService.newestKnownMigration`).
- `rules.csv` of the data export gets `category_hint` as its **last** column; all earlier columns are
  unchanged (`docs/contracts/data-export-csv.md`).
- The transactions CSV, the source contracts, the health endpoint and the data folder are untouched.

## Left out

Filed as separate issues: a rule with only a hint, pre-filling the hint in an offered rule, a filter on
the hint and showing it on a transaction, a hint on bank or CSV rows.
