# 298: a `builtin` column in `income_sources.csv`

## What and why

#296 added the built-in income source "Paid by the business" and left it in the data export as an ordinary irregular source, because the file had
no column that says it is built in. A reader of the zip could not tell it from a source the owner typed, and could not tell that its received
amount is worked out from the private expenses and not from a bank row.

## Decisions

- **One column at the end, `builtin`**, `yes` for the built-in source and `no` for every other, the yes/no flag of the contract. It is read from
  `IncomeSource.builtIn()`, never from the name, as the view does.
- **A flag, not the stored code** (`business_paid`): there is one built-in source and the contract's other flags are `yes`/`no`; a second built-in
  source would be a new decision with its own column or value.
- **Backwards compatible**: a column added at the end of an existing file; no row, other column or file changed.
- **Decision 296** said the source is not marked in the export; that line is now outdated and is left as written there (history).
