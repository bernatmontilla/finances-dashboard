# 280: investment values from a CSV file

Part of bundle #642 (M8), a follow-up of [124-investment-put-in.md](124-investment-put-in.md): the value of an investment account is its
newest balance, so values from a file are balances, stored the way [266](266-balance-per-csv-row.md) stores the balance days of a bank
file, with the marks of [533](533-imported-balance-rows.md), [534](534-removed-imported-day.md) and the refused-row rule of
[535](535-balance-days-around-a-refused-row.md).

## What was decided

- **A file of values** is a mapping with a date column and a "balance after" column and **no amount** (`CsvMapping.valuesOnly()`).
  It is complete without an amount. It makes no transaction; each row is the value of the account on that date. The existing import
  pages are used: upload, preview with the column choices, report. The preview says "values can be stored" instead of "can be
  imported" and the report leaves out the transaction counts.
- **Only an account of kind investment takes one** (`CsvImportService.requireValuesAccount`, `MAPPING_INCOMPLETE` otherwise): on another
  kind the same mapping would store a balance a day from a file the owner meant as a list of transactions. The account must be
  fed by CSV files like any importing account (source `csv`); a manual investment account keeps typing its values.
- **The mapping is proposed** for an investment account when the file holds nothing but a date and one number: the number is read as the
  value instead of as an amount (`CsvImportService.asValuesFile`). Any other column (name, description, reference, IBAN, debit, credit,
  a second number) keeps the proposal a list of transactions. The owner changes either way in the preview. The mapping is saved after
  an import that stored values, so the next file is read the same way.
- **The same rules as balances**: a date that already has a balance, whoever made it, is left alone; the same date and value adds
  nothing; a typed, corrected, bank or unmarked row is never replaced; a removed imported value stays removed. Every row of a values
  file is a whole value (never *partial*, #533), so a later file may **correct** a value an earlier import stored (the report says
  how many it completed), but never a typed one.
- **One value per date.** The same date with the same value twice is one value. The same date with different values is refused
  (`DATE_REPEATED`) and the date is left out and named: no row can be called the right one, and an investment value has no "last row
  of the day". Another row refused (no value, not a number, a date that does not exist, a date in the future) leaves out only its
  own date, as in 535; unlike a bank file, a row whose date cannot be read blocks nothing else, because no value depends on the
  order or on the other rows of its day.
- The newest value is `NOT_DETERMINABLE` when a refused row is on or after the newest date that has a value, as in 535.

- A later file replaces an earlier import's value for a date even when that file is older: the file read last is taken as the more
  correct one, and the report counts the replaced values (`import.report.valuesCorrected`); it does not list them. Typed values are safe.

## Compatible

No migration, no property, no change to the transactions CSV, the data export or the backup. The new refusal reasons have messages.
