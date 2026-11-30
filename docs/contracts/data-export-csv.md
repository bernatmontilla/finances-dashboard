# Contract: data export CSV (version 1)

Settings can export the owner's data as **one zip with one CSV file per table**, for a spreadsheet
or another tool. This file describes that zip. The transactions file is the format of
[transactions-csv.md](transactions-csv.md), unchanged, but all transactions, without a filter.

The zip is for **reading elsewhere only**: it is not a backup and cannot be restored (the backup
file does that). It holds only what is stored; no figure that is worked out from it (what is
reserved so far, what is still to come, the fixed costs of the month) is a column, because such a
figure belongs with its age on the page that shows it.

This file is a public interface (`AGENTS.md`, hard rule 4): change it only backwards-compatibly.
Columns are only ever **added at the end** of a file; a column is never renamed, reordered, removed
or given another meaning, and a file is never removed from the zip. Anything else needs a version 2
next to this one.

## The zip

- Named `finances-export-<yyyy-MM-dd>.zip`.
- Exactly these entries, in this order: `transactions.csv`, `accounts.csv`, `balances.csv`,
  `categories.csv`, `rules.csv`, `reservations.csv`, `fixed_costs.csv`, `after_tax_values.csv`,
  `after_tax_reserved.csv`. A file with no rows is still there, holding the header line only.
- The ids tie the files together: `account_id` is an account's `id` in `accounts.csv`,
  `category_id` a category's `id`, `transaction_id` a transaction's `id` in `transactions.csv`,
  `follows_id` a reservation's `id`, `value_id` an after-tax value's `id`.

## Every file

- UTF-8 **with a byte-order mark** at the start (a tool that does not want it strips the first
  three bytes). Comma separated, lines end with CRLF, the first line is the header with the column
  names below. RFC 4180 quoting, as in the transactions file.
- **Formula guard**: a text field that starts with `=`, `+`, `-`, `@`, a tab or a CR is written with
  a single `'` in front. Only text columns are guarded; ids (`id`, `*_id`), `position`, dates,
  moments, amounts and cents are written as they are, so `-12.34` stays a number. Names, labels,
  IBANs and codes are text.
- Amounts are euros as a decimal with a point and two decimals (`-1234.56`), next to the exact whole
  cents. The currency is always `EUR`. Dates are ISO `yyyy-MM-dd`. A moment is UTC, as
  `2026-10-10T08:00:00Z`. A yes/no flag is `yes` or `no`. A missing value is an empty field.
- Rows are ordered by `id`, oldest first, except `rules.csv` (by `position`).

## transactions.csv

See [transactions-csv.md](transactions-csv.md): the same columns, every transaction, newest booking
date first.

## accounts.csv

Every account: active, archived, and the one of the private-expenses source (source `bookkeeping`),
because transactions name it.

| Column | Content |
|---|---|
| `id` | the account's number |
| `name` | the name |
| `scope` | `private` or `business` |
| `kind` | `current`, `savings`, `investment` or `debt` |
| `source` | `manual`, `csv`, `bank` or `bookkeeping` |
| `iban` | the IBAN; empty when none |
| `currency` | `EUR` |
| `archived` | `yes` when archived |

## balances.csv

Every balance row of every account. A debt holds the amount owed, as stored (positive). A balance
typed in or imported has no `balance_type`, `as_of` or `as_of_basis`; a balance a bank reported
has a `balance_type` and an `as_of_basis`, and an `as_of` unless the basis is `bank_date`.

| Column | Content |
|---|---|
| `id` | the balance row's number |
| `account_id` | the account |
| `account` | the account's name |
| `balance_date` | the day the balance is from |
| `amount` | decimal euros |
| `amount_cents` | the same in whole cents |
| `currency` | `EUR` |
| `entered_at` | when it was stored (UTC) |
| `balance_type` | the bank's balance type (for example booked or available); empty for a typed or imported one |
| `as_of` | when the bank says the balance was correct (UTC); empty for a typed or imported one and when `as_of_basis` is `bank_date` (the age is then the day `balance_date`) |
| `as_of_basis` | how `as_of` is known: `bank_time` (the bank's timestamp), `bank_date` (only a date from the bank), `fetched` (the bank said nothing; `as_of` is when it was fetched); empty for a typed or imported one. The basis, not an empty `as_of`, marks a bank row |

## categories.csv

| Column | Content |
|---|---|
| `id` | the category's number |
| `name` | the name |
| `scope` | `private` or `business`; empty when it applies to both |
| `archived` | `yes` when no longer offered |

## rules.csv

The category rules in the order they are tried (`position`); the first that matches wins. A part
that is empty is not part of the rule.

| Column | Content |
|---|---|
| `id` | the rule's number |
| `position` | the order the rules are tried in |
| `category_id` | the category the rule sets |
| `category` | that category's name |
| `counterparty` | text the counterparty contains |
| `counterparty_iban` | the counterparty's IBAN |
| `description_words` | words that must all occur in the description |
| `account_id` | limited to this account |
| `account` | that account's name |
| `scope` | limited to accounts of this scope |
| `direction` | `in` or `out`; empty for both |

## reservations.csv

Open and closed reservations. What is reserved so far on a day is worked out from `anchor_date` and
`anchor_cents` (how much was reserved on which day) and the due date; it is not a column.

| Column | Content |
|---|---|
| `id` | the reservation's number |
| `name` | the name |
| `scope` | `private` or `business` |
| `amount` | the amount to reserve, decimal euros |
| `amount_cents` | the same in whole cents |
| `currency` | `EUR` |
| `due_date` | the day it is due |
| `yearly` | `yes` when it comes round every year |
| `status` | `open` or `closed` |
| `closed_at` | when it was closed (UTC); empty while open |
| `transaction_id` | the transaction it was closed against; empty while open and when closed without one |
| `follows_id` | the reservation this one follows (a yearly round); may be empty |
| `created_at` | when it was created (UTC) |
| `changed_at` | when the owner last edited it (UTC); empty until then |
| `anchor_date` | the day `anchor_amount` was reserved |
| `anchor_amount` | how much was reserved on `anchor_date`, decimal euros |
| `anchor_cents` | the same in whole cents |

## fixed_costs.csv

Running, paused and ended fixed costs.

| Column | Content |
|---|---|
| `id` | the fixed cost's number |
| `name` | the name |
| `scope` | `private` or `business` |
| `amount` | the amount of one charge, decimal euros |
| `amount_cents` | the same in whole cents |
| `currency` | `EUR` |
| `rhythm` | how often it is charged (for example `monthly`, `half_yearly`, `yearly`) |
| `first_due` | the first charge; sets the day and the months |
| `counterparty` | who is paid; may be empty |
| `counterparty_iban` | the IBAN of who is paid; may be empty |
| `account_id` | the account it leaves from; may be empty |
| `account` | that account's name |
| `paused_at` | when it was paused (UTC); empty while it runs |
| `ended_on` | the last day it may be charged; empty until ended |
| `created_at` | when it was created (UTC) |
| `changed_at` | when the owner last edited it (UTC); empty until then |

## after_tax_values.csv

Every distinct value the after-tax source answered, oldest first.

| Column | Content |
|---|---|
| `id` | the value's number |
| `received_at` | when we received it (UTC) |
| `as_of` | when the source says it calculated it (UTC) |
| `available` | what the source says is free after tax, decimal euros |
| `available_cents` | the same in whole cents |
| `gross_balance` | the gross balance the source sent, decimal euros; empty when none |
| `gross_balance_cents` | the same in whole cents; empty when none |
| `currency` | `EUR` |
| `mismatch` | `yes` when gross minus the reserved lines is not `available` |

## after_tax_reserved.csv

What the source held back, one row per line, in the order the source sent them.

| Column | Content |
|---|---|
| `value_id` | the value in `after_tax_values.csv` |
| `position` | the line's place in the source's order, from 0 |
| `label` | the source's label for the line |
| `amount` | decimal euros |
| `amount_cents` | the same in whole cents |
| `currency` | `EUR` |
