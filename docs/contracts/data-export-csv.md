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
  `after_tax_reserved.csv`, `fixed_cost_paid.csv`, `fixed_cost_unpaid.csv`, `fixed_cost_skipped.csv`,
  `fixed_cost_matches.csv`, `fixed_cost_prices_kept.csv`, `fixed_cost_proposals.csv`,
  `fixed_cost_proposal_charges.csv`, `fixed_cost_rejections.csv`, `income_sources.csv`,
  `income_expected.csv`, `income_choices.csv`, `budgets.csv`, `transfer_choices.csv`,
  `transfer_rejections.csv`, `splits.csv`, `split_parts.csv`, `category_choices.csv`, `review_skips.csv`, `investment_flows.csv`, `savings_goals.csv`, `debts.csv`, `debt_terms.csv`, `appearance.csv`, `inbox_start.csv`, `notification_settings.csv`, `notification_switches.csv`, `advances.csv`, `advance_settlements.csv`, `fixed_cost_proposal_exclusions.csv`, `debt_lenders.csv`, `debt_links.csv`, `debt_link_rejections.csv`, `split_no_category_parts.csv`, `debt_fixed_costs.csv`, `own_ibans.csv`, `no_category_marks.csv`, `income_pauses.csv`, `income_proposals.csv`, `income_proposal_charges.csv`, `income_rejections.csv`, `business_fixed_costs.csv`, `investment_flow_rejections.csv`, `automation_settings.csv`. A file with no rows is still there, holding the header line only.
- All files are read from one committed state of the database: a change committed while the zip is written is in every file or in none, so the ids below always tie the files together.
- The ids tie the files together: `account_id` is an account's `id` in `accounts.csv`,
  `category_id` a category's `id`, `transaction_id` a transaction's `id` in `transactions.csv`,
  `follows_id` a reservation's `id`, `value_id` an after-tax value's `id`, `fixed_cost_id` a fixed
  cost's `id` in `fixed_costs.csv`, `proposal_id` a proposal's `id` in `fixed_cost_proposals.csv` (in `income_proposal_charges.csv`: in `income_proposals.csv`), `source_id` an income source's
  `id` in `income_sources.csv`, `advance_id` an advance's `id` in `advances.csv`; `with_transaction_id`, `out_transaction_id` and `in_transaction_id`
  are transaction ids in `transactions.csv`.

## Every file

- UTF-8 **with a byte-order mark** at the start (a tool that does not want it strips the first
  three bytes). Comma separated, lines end with CRLF, the first line is the header with the column
  names below. RFC 4180 quoting, as in the transactions file.
- **Formula guard**: a text field that starts with `=`, `+`, `-`, `@`, a tab or a CR is written with
  a single `'` in front. Only text columns are guarded; ids (`id`, `*_id`), `position`, dates,
  moments, amounts and cents are written as they are, so `-12.34` stays a number. Names, labels,
  IBANs and codes are text.
- Amounts are a decimal with a point and two decimals (`-1234.56`), next to the exact whole
  cents. The currency is the one of the installation, the same on every row: `EUR` unless the owner chose another one. Dates are ISO `yyyy-MM-dd`. A moment is UTC, as
  `2026-10-10T08:00:00Z`. A yes/no flag is `yes` or `no`. A missing value is an empty field.
- Rows are ordered by `id`, oldest first, except `rules.csv` (by `position`) and the files with no
  `id`, which are ordered by their key: `fixed_cost_id` then `month` (`fixed_cost_paid.csv`,
  `fixed_cost_unpaid.csv`, `fixed_cost_skipped.csv`, `fixed_cost_matches.csv`), `fixed_cost_id` then
  `transaction_id` (`fixed_cost_prices_kept.csv`), `proposal_id` then `transaction_id`
  (`fixed_cost_proposal_charges.csv`), `source_id` then `month` (`income_expected.csv`),
  `transaction_id` (`income_choices.csv`, `transfer_choices.csv`, `splits.csv`, `category_choices.csv`, `review_skips.csv`), `category_id` then
  `from_month` (`budgets.csv`), `out_transaction_id` then `in_transaction_id`
  (`transfer_rejections.csv`), `kind` (`notification_switches.csv`), `advance_id` then `transaction_id` (`advance_settlements.csv`), `transaction_id` (`fixed_cost_proposal_exclusions.csv`), `id` (`own_ibans.csv`), `transaction_id` (`no_category_marks.csv`), `proposal_id` then `transaction_id` (`income_proposal_charges.csv`), `source_ref` (`business_fixed_costs.csv`), `transaction_id` (`investment_flow_rejections.csv`). `split_parts.csv`, `advances.csv` and `split_no_category_parts.csv` are ordered by
  `transaction_id` then `position`, not by `id`, because editing a split keeps a part's `id` by position, so `id` order is not the
  owner's order. `after_tax_reserved.csv` keeps the source's order.
- A `month` is `yyyy-MM`, as stored.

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
| `currency` | the currency of the installation, `EUR` by default |
| `archived` | `yes` when archived |
| `archived_on` | the day it was archived, `yyyy-MM-dd`; empty when it is not archived, or was archived before the day was stored (added at the end: issue #328) |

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
| `amount` | decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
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
| `category_hint` | the bookkeeping tool's `category_hint` a private expense must have (whole, ignoring case); empty for none. Added last (issue #171); never the only part of a rule |

## reservations.csv

Open and closed reservations. What is reserved so far on a day is worked out from `anchor_date` and
`anchor_cents` (how much was reserved on which day) and the due date; it is not a column.

| Column | Content |
|---|---|
| `id` | the reservation's number |
| `name` | the name |
| `scope` | `private` or `business` |
| `amount` | the amount to reserve, decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `due_date` | the day it is due |
| `yearly` | `yes` when it comes round every year |
| `status` | `open` or `closed` |
| `closed_at` | when it was closed (UTC); empty while open |
| `transaction_id` | the transaction it was closed against; empty while open and when closed without one |
| `follows_id` | the reservation this one follows (a yearly round); may be empty |
| `created_at` | when it was created (UTC) |
| `changed_at` | when the owner last edited it (UTC); empty until then |
| `anchor_date` | the day `anchor_amount` was reserved |
| `anchor_amount` | how much was reserved on `anchor_date`, decimal amount |
| `anchor_cents` | the same in whole cents |

## fixed_costs.csv

Running, paused and ended fixed costs.

| Column | Content |
|---|---|
| `id` | the fixed cost's number |
| `name` | the name |
| `scope` | `private` or `business` |
| `amount` | the amount of one charge, decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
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
| `category_id` | the category the owner gave it by hand (issue #194); may be empty |
| `category` | that category's name |
| `transfer_by_hand` | `yes` when the owner marked it as a transfer to one of their own accounts (issue #482), otherwise `no`; added at the end, the earlier columns are unchanged |

## after_tax_values.csv

Every distinct value the after-tax source answered, oldest first.

| Column | Content |
|---|---|
| `id` | the value's number |
| `received_at` | when we received it (UTC) |
| `as_of` | when the source says it calculated it (UTC) |
| `available` | what the source says is free after tax, decimal amount |
| `available_cents` | the same in whole cents |
| `gross_balance` | the gross balance the source sent, decimal amount; empty when none |
| `gross_balance_cents` | the same in whole cents; empty when none |
| `currency` | the currency of the installation, `EUR` by default |
| `mismatch` | `yes` when gross minus the reserved lines is not `available` |
| `set_apart` | `yes` when the value comes from an earlier after-tax source than the configured one and is set apart: it is not the current value and not in the history (issue #45); `no` otherwise, and `no` for every row when no source is configured. A database from before this column exports `no`. Set-apart values and their lines stay in both files until the owner removes them |

## after_tax_reserved.csv

What the source held back, one row per line, in the order the source sent them.

| Column | Content |
|---|---|
| `value_id` | the value in `after_tax_values.csv` |
| `position` | the line's place in the source's order, from 0 |
| `label` | the source's label for the line |
| `amount` | decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |

## fixed_cost_paid.csv

The months the owner ticked as paid, one row per fixed cost and month. A month that counts as paid
because a transaction was matched to it has no row here (see `fixed_cost_matches.csv`).

| Column | Content |
|---|---|
| `fixed_cost_id` | the fixed cost |
| `fixed_cost` | its name |
| `month` | the month that was ticked |
| `ticked_at` | when it was ticked (UTC) |

## fixed_cost_unpaid.csv

The months the owner unticked although a transaction was matched to them.

| Column | Content |
|---|---|
| `fixed_cost_id` | the fixed cost |
| `fixed_cost` | its name |
| `month` | the month that was unticked |
| `unticked_at` | when it was unticked (UTC) |

## fixed_cost_skipped.csv

The months in which the owner said a missing charge is not coming.

| Column | Content |
|---|---|
| `fixed_cost_id` | the fixed cost |
| `fixed_cost` | its name |
| `month` | the month that was skipped |
| `skipped_at` | when it was skipped (UTC) |

## fixed_cost_matches.csv

The booked transaction that marks a month of a fixed cost paid: matched by the app, or chosen by the owner.

| Column | Content |
|---|---|
| `fixed_cost_id` | the fixed cost |
| `fixed_cost` | its name |
| `month` | the month of the expected charge |
| `transaction_id` | the transaction, in `transactions.csv` |
| `matched_at` | when it was matched or chosen (UTC) |
| `chosen_by_hand` | `yes` when the owner chose or changed it, `no` when the app matched it |

## fixed_cost_prices_kept.csv

The charges whose price the owner accepted as it was ("keep the amount").

| Column | Content |
|---|---|
| `fixed_cost_id` | the fixed cost |
| `fixed_cost` | its name |
| `transaction_id` | the charge, in `transactions.csv` |
| `amount` | the price that was kept, decimal amount, positive (the charge is negative in `transactions.csv`); empty when it was not stored |
| `amount_cents` | the same in whole cents; empty when it was not stored |
| `currency` | the currency of the installation, `EUR` by default |
| `kept_at` | when it was kept (UTC) |

## fixed_cost_proposals.csv

Every stored proposal of a fixed cost, also one that is hidden now because a fixed cost or a
rejection covers it. A proposal is detected from the transactions; each detection brings its
amount, rhythm and dates up to date, so `latest_booked` dates the amount, while `detected_at` says
when the proposal was first stored.

| Column | Content |
|---|---|
| `id` | the proposal's number |
| `name` | the name it was given |
| `scope` | `private` or `business` |
| `counterparty` | who was paid; may be empty |
| `counterparty_iban` | the IBAN of who was paid; may be empty |
| `amount` | the amount of the newest charge, decimal amount, positive |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `rhythm` | how often it repeats (for example `monthly`, `yearly`) |
| `first_due` | the booking date of the oldest charge of the run; sets the day and the first month |
| `latest_booked` | the booking date of the newest charge |
| `detected_at` | when the proposal was first stored (UTC); the other columns follow the newest detection |

## fixed_cost_proposal_charges.csv

The charges each proposal rests on.

| Column | Content |
|---|---|
| `proposal_id` | the proposal |
| `transaction_id` | the charge, in `transactions.csv` |

## fixed_cost_rejections.csv

What the owner said is not a fixed cost ("not a fixed cost").

| Column | Content |
|---|---|
| `id` | the rejection's number |
| `scope` | `private` or `business` |
| `name` | the name of the proposal that was rejected |
| `counterparty_iban` | its IBAN; may be empty |
| `amount` | its amount, decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `rejected_at` | when it was rejected (UTC) |

## income_sources.csv

Where the private income comes from, entered by hand. What was received is not a column: it is
worked out from the booked incoming transactions and belongs with its age on the page.

| Column | Content |
|---|---|
| `id` | the source's number |
| `name` | the name |
| `kind` | `repeating` or `irregular` |
| `amount` | the amount of one payment, decimal amount; empty for an irregular source |
| `amount_cents` | the same in whole cents; empty for an irregular source |
| `currency` | the currency of the installation, `EUR` by default |
| `rhythm` | how often it pays (for example `monthly`, `yearly`); empty for an irregular source |
| `first_due` | the first expected payment; empty for an irregular source |
| `ended_on` | the last day it may pay; empty until ended and for an irregular source |
| `counterparty` | who pays it; may be empty |
| `counterparty_iban` | the IBAN of who pays it; may be empty |
| `created_at` | when it was created (UTC) |
| `changed_at` | when the owner last edited it (UTC); empty until then |
| `builtin` | `yes` for the one source the dashboard keeps itself, "Paid by the business" (issue #296, #298), `no` for every source the owner entered. Added at the end later: a reader of version 1 files without it reads every source as `no` |

## income_expected.csv

The amount the owner expects from an irregular source in one month.

| Column | Content |
|---|---|
| `source_id` | the source |
| `source` | its name |
| `month` | the month |
| `amount` | the expected amount, decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `set_at` | when it was set (UTC) |

## income_choices.csv

The owner's word about one booked incoming transaction. It beats the match by payer.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `source_id` | the source it counts for; empty when the owner said it is income of no source |
| `source` | that source's name; empty with `source_id` |
| `month` | the month it counts for; empty with `source_id` |
| `chosen_at` | when the owner chose (UTC) |

## budgets.csv

A row means "from `from_month` on, the limit is this". The limit of a month is the row with the
greatest `from_month` not after it. What was spent is not a column.

| Column | Content |
|---|---|
| `category_id` | the category |
| `category` | its name |
| `from_month` | the first month the limit applies to |
| `limit` | the monthly limit, decimal amount; empty when the budget was removed from this month on |
| `limit_cents` | the same in whole cents; empty when removed |
| `currency` | the currency of the installation, `EUR` by default |
| `set_at` | when it was set (UTC) |

## transfer_choices.csv

The owner's word that a booked transaction is, or is not, a transfer between their own accounts.
Whether a row counts as a transfer now is the `transfer` column of `transactions.csv`.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `choice` | `transfer` or `not_transfer` |
| `with_transaction_id` | the other side, when the owner paired by hand or broke a pair; otherwise empty |
| `set_at` | when the owner chose (UTC) |

## transfer_rejections.csv

Proposed pairs the owner said are no pair.

| Column | Content |
|---|---|
| `out_transaction_id` | the outgoing side, in `transactions.csv` |
| `in_transaction_id` | the incoming side, in `transactions.csv` |
| `set_at` | when it was rejected (UTC) |

## splits.csv

A transaction the owner split over several categories. `amount` is the transaction's amount when
the split was saved; when it differs from the transaction in `transactions.csv`, the bank changed
the amount since and the split needs review (worked out by the reader, not a column).

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `amount` | the amount the split was made for, decimal amount, signed like the transaction |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `set_at` | when the split was saved (UTC) |

## split_parts.csv

The parts of each split that have a category, in the owner's order. A part that is advanced for a person (issue #156) is not here: it is in
`advances.csv`, so a name never stands where a category belongs. On a split with advanced parts these parts therefore do not add up to the amount
of `splits.csv`; the advanced parts make up the rest. The same holds for a part without a category (issue #258): it is in
`split_no_category_parts.csv`, not here.

| Column | Content |
|---|---|
| `id` | the part's number |
| `transaction_id` | the split's transaction |
| `position` | the part's place, from 1 |
| `category_id` | the part's category |
| `category` | its name |
| `amount` | the part's amount, decimal amount, signed like the transaction |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `note` | the owner's note; may be empty |

## category_choices.csv

The category the owner chose by hand for a transaction, one row per choice, as stored. A category a
rule gave is not here, and neither is whether the choice shows now (a split or a transfer hides it
in `transactions.csv`): the `category` column there is the one that counts.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `category_id` | the chosen category |
| `category` | its name (an archived category keeps its name) |
| `set_at` | when the owner chose (UTC) |

## review_skips.csv

The transactions the owner left uncategorised in the review inbox ("Leave uncategorised"), one row
per mark, as stored. A row is not removed from this file when a rule later categorises the
transaction.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `set_at` | when the owner left it (UTC) |

## investment_flows.csv

What the owner put into an investment account and took out of it (issue #124), one row per entry,
as entered. The amount is signed: positive for a deposit, negative for a withdrawal. The amount put
in of an account is the sum of its rows. Ordered by `id`.

| Column | Content |
|---|---|
| `id` | the entry's number |
| `account_id` | the account, in `accounts.csv` |
| `account` | the account's name |
| `flow_date` | the day the money moved |
| `direction` | `deposit` or `withdrawal` |
| `amount` | decimal amount, negative for a withdrawal |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `entered_at` | when it was typed in (UTC) |
| `transaction_id` | the transaction it was confirmed from or linked to, in `transactions.csv` (issue #279); empty for an entry no transaction backs |

## savings_goals.csv

The savings goals the owner entered by hand on savings and investment accounts (issue #126), one row per
goal, as stored. Progress, what is still needed and the monthly amount are worked out when read, from the
account's newest balance and today, so they are not in this file. A reached goal is a row with
`status` `reached`. Ordered by `id`.

| Column | Content |
|---|---|
| `id` | the goal's number |
| `account_id` | the account, in `accounts.csv` |
| `account` | the account's name |
| `name` | the goal's name (text) |
| `target` | decimal amount |
| `target_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `target_date` | the day the goal is meant to be reached; empty when there is none |
| `share` | decimal amount of the account's balance set aside for the goal; empty when it has no fixed share: it is then filled from what the balance leaves for it (all of it when it is the only open goal) |
| `share_cents` | the same in whole cents; empty with no share |
| `status` | `active`, `paused` or `reached` |
| `created_at` | when it was entered (UTC) |
| `changed_at` | when it was last changed (UTC); empty when never |

## debts.csv

The kind of each debt account that has one (issue #125): `general` or `student`. Only an account of
kind `debt` that the owner chose a kind for has a row. Ordered by `account_id`.

| Column | Content |
|---|---|
| `account_id` | the account, in `accounts.csv` |
| `account` | the account's name |
| `debt_kind` | `general` (a general loan, fixed payment) or `student` (a student loan, which can pause) |
| `entered_at` | when the kind was first chosen (UTC) |

## debt_terms.csv

The interest rate and monthly payment of a debt from a day on, as entered (issue #125), one row per
entry, so a change of rate or payment is a new row with its own `applies_from`. The terms in force
on a day are the row with the newest `applies_from` on or before it. Ordered by `id`.

| Column | Content |
|---|---|
| `id` | the entry's number |
| `account_id` | the account, in `accounts.csv` |
| `account` | the account's name |
| `applies_from` | the day the terms apply from |
| `rate_percent` | the yearly interest rate in percent, with three decimals (`2.565`) |
| `rate_thousandths` | the same in thousandths of a percent (`2565`) |
| `monthly_amount` | the monthly payment, decimal amount |
| `monthly_amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `pause` | `yes` when the payment is 0 (a pause of a student loan) |
| `entered_at` | when it was typed in (UTC) |

## appearance.csv

The theme, the pages in the menu and how the business counts in net worth, as the owner chose in Settings (issues #305 and #846): exactly one row, always present. `theme` is `system` until the owner saves a choice, so a
database from before this file existed exports `system` with an empty `changed_at`.

| Column | Content |
|---|---|
| `theme` | `system` (follow the device), `light` or `dark` |
| `changed_at` | when the owner last saved the theme (UTC); empty until the first save |
| `menu_pages` | which saving and budget pages the menu shows: `used` (only the ones in use, the default) or `all`. Added later, after the columns before it |
| `setup_hidden_at` | when the owner hid the first setup list on Today (UTC); empty while it may be shown. Added later, after the columns before it |
| `currency` | the currency of every amount of the installation (ISO 4217), `EUR` until the owner chooses another one. Added later, after the columns before it |
| `net_worth_business` | how the business counts in net worth: `available` (Business available, the default), `accounts` (the balances of its accounts) or `none`. Added later, after the columns before it |
| `language` | the language of the pages: `en` until the owner chooses another one, `nl` or `es`. Added later, after the columns before it. Amounts and dates in these files never follow it |
| `today_blocks` | the blocks of Today in the order the owner chose, with a space between them and a `-` before one that is hidden (`spent`, `number`, `needs`, `coming`, `budgets`, `reserved`, `goals`, `accounts`); empty for the order of the app. Added later, as the last column |

## inbox_start.csv

The day the review inbox starts asking (issue #309): exactly one row, always present. Transactions booked before `start_date` are not in the
inbox or its counts; they keep whatever category they have, and the category rules still apply to them. Added at the end of the zip, so the
first 32 entries are unchanged and the contract stays at version 1.

| Column | Content |
|---|---|
| `start_date` | the first booking day the inbox asks about (ISO date); by default the first day of the previous month at the time the database was migrated |
| `changed_at` | when the owner last saved the date (UTC); empty until the first save |

## notification_settings.csv

The owner's switch for notifications (issue #318): exactly one row, always present. `include_amounts_and_names` is `no` until the owner turns it on,
so a database from before this file existed exports `no` with an empty `changed_at`. Added at the end of the zip, so the first 33 entries are
unchanged and the contract stays at version 1.

| Column | Content |
|---|---|
| `include_amounts_and_names` | `yes` when a notification may carry amounts and the names of fixed costs, accounts and counterparties, else `no` |
| `changed_at` | when the owner last saved the notification settings (UTC); empty until the first save |
| `free_to_spend_below_cents` | the threshold (issue #320), in whole cents, below which a notification says Private free to spend is low; `0` (the default) means only below zero. Added at the end of the file; a database from before it exports `0` |
| `digest_day` | the day of the week the weekly to-do digest is sent (issue #322), `1` (Monday) to `7` (Sunday); `7` (the default) for a database from before it |
| `digest_time` | the time of day it is sent, `HH:mm` in the application's time zone; `19:00` (the default) for a database from before it |
| `business_available_below_cents` | the threshold (issue #439), in whole cents, below which a notification says Business available is low; `0` (the default) means only below zero. Added at the end of the file; a database from before it exports `0` |
| `forecast_warn_below_cents` | the forecast warning threshold the owner set in Settings (issue #210), in whole cents: the overview and a notification warn when the lowest expected balance is below it or below zero. Added at the end of the file; empty when the owner has not set one (the setting of the installation applies), which is what a database from before it exports |

## notification_switches.csv

The kinds of notification the owner switched on or off (issue #318), one row per kind that was ever saved; a kind with no row is on. Ordered by
`kind`. A file with no rows is still there, holding the header line only. Added at the end of the zip, after `notification_settings.csv`.

| Column | Content |
|---|---|
| `kind` | the kind of notification, as a lower-case code (`budget_passed`, for example) |
| `enabled` | `yes` when the kind is on, `no` when the owner switched it off |
| `changed_at` | when the owner last changed this kind (UTC) |

## advances.csv

The parts of a split that the owner advanced for a person (issue #156), in the owner's order within each transaction. Money paid for someone else: such
a part is no spending of the owner, so it is in no category and not in `split_parts.csv`. Added at the end of the zip, after
`notification_switches.csv`, so the first 35 entries are unchanged and the contract stays at version 1. Ordered by `transaction_id` then `position`. A
file with no rows is still there, holding the header line only.

| Column | Content |
|---|---|
| `id` | the advance's number; it stays the same while the split's advanced part keeps its place |
| `transaction_id` | the transaction that was paid, in `transactions.csv` |
| `position` | the place among the advanced parts of that transaction, from 1 (its own count, apart from the category parts) |
| `person` | the name the part is advanced for, as the owner typed it (text) |
| `amount` | what was advanced, decimal amount, negative like the transaction |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `note` | the owner's note; may be empty |
| `written_off_at` | when the owner wrote the advance off (UTC); empty when it was not (issue #517, added at the end) |
| `written_off_category_id` | the category the written-off rest counts in, a `category_id` of `categories.csv`; empty when not written off (issue #517) |
| `written_off_category` | that category's name (text); empty when not written off (issue #517) |

What is still open of an advance is not a column: it is the size minus the matching rows of `advance_settlements.csv` whose transaction is still
booked, not a transfer and still reported (worked out by the reader). An advance with a `written_off_at` owes nothing: the same rest (never below 0)
counts as the owner's spending, in the booking month of `transaction_id`, in the written-off category. The three columns are new at the end of the
file: a reader that knows the first eight columns keeps working, and the contract stays at version 1.

## advance_settlements.csv

What an incoming transaction paid back of an advance (issue #156): one row per advance and incoming transaction. The amounts of one transaction add up
to at most its own amount (since issue #518 an incoming transaction may be larger than what it pays back: the rest counts as it would without the link). Added at the end of the zip, after `advances.csv`. Ordered by `advance_id` then `transaction_id`. A file with no rows is still
there, holding the header line only.

| Column | Content |
|---|---|
| `advance_id` | the advance, in `advances.csv` |
| `transaction_id` | the incoming transaction that paid back, in `transactions.csv` |
| `amount` | the part of that transaction that paid back this advance, decimal amount, more than zero |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `set_at` | when the owner linked it (UTC) |

## fixed_cost_proposal_exclusions.csv

The charges the owner left out of fixed cost proposals with *Not part of it* (issue #133): a one-off charge that sat in a run of charges that repeat.
Proposals are worked out without these transactions until the owner counts one again, and a row goes only then. Added at the end of the zip, after
`advance_settlements.csv`, so the first 37 entries are unchanged and the contract stays at version 1. Ordered by `transaction_id`. A file with no rows
is still there, holding the header line only.

| Column | Content |
|---|---|
| `transaction_id` | the transaction that was left out, in `transactions.csv` |
| `excluded_at` | when it was left out (UTC) |

## debt_lenders.csv

The lender of a debt (issue #287): the IBAN or name the payments of the debt go to, as the owner entered it; at least one of the two is
filled. One row per debt that has one. Ordered by `account_id`. A file with no rows is still there, holding the header line only. Added at the end
of the zip, after `fixed_cost_proposal_exclusions.csv`.

| Column | Content |
|---|---|
| `account_id` | the debt account, in `accounts.csv` |
| `account` | the account's name |
| `counterparty_name` | the lender's name; empty when only an IBAN was entered |
| `counterparty_iban` | the lender's IBAN, without spaces, upper case; empty when only a name was entered |
| `changed_at` | when the lender was last entered or changed (UTC) |

## debt_links.csv

The payments of a debt the owner confirmed (issue #287): the transaction that paid it. A transaction is linked to at most one debt. Ordered by
`transaction_id`. A file with no rows is still there, holding the header line only. Added at the end of the zip, after `debt_lenders.csv`.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `account_id` | the debt account, in `accounts.csv` |
| `account` | the debt account's name |
| `linked_at` | when the owner confirmed it (UTC) |

## debt_link_rejections.csv

The suggested payments the owner dismissed for a debt (issue #287), so they are not suggested again for it. Ordered by `account_id`, then
`transaction_id`. A file with no rows is still there, holding the header line only. Added at the end of the zip, after `debt_links.csv`.

| Column | Content |
|---|---|
| `account_id` | the debt account, in `accounts.csv` |
| `account` | the debt account's name |
| `transaction_id` | the transaction, in `transactions.csv` |
| `rejected_at` | when it was dismissed (UTC) |

## split_no_category_parts.csv

The parts of a split that the owner chose "No category" for (issue #258), in the owner's order within each transaction. Such a part is the owner's
spending without a category: it is not in `split_parts.csv`, so no category id ever stands for "none". Added at the end of the zip, after
`debt_link_rejections.csv`, so the first 41 entries are unchanged and the contract stays at version 1. Ordered by `transaction_id` then `position`. A
file with no rows is still there, holding the header line only.

| Column | Content |
|---|---|
| `id` | the part's number; it stays the same while the split's part keeps its place |
| `transaction_id` | the transaction that was split, in `transactions.csv` |
| `position` | the place among the parts without a category of that transaction, from 1 (its own count, apart from the other kinds of part) |
| `amount` | the size of the part, decimal amount, with the sign of the transaction |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `note` | the owner's note; may be empty |

## debt_fixed_costs.csv

The fixed cost that stands for the monthly payment of a debt (issue #288), so the debt's page links to it. At most one per debt, and a fixed
cost stands for one debt only; the row is gone when the owner removes the fixed cost. Ordered by `account_id`. A file with no rows is still
there, holding the header line only. Added at the end of the zip, after `split_no_category_parts.csv`.

| Column | Content |
|---|---|
| `account_id` | the debt account, in `accounts.csv` |
| `account` | the debt account's name |
| `fixed_cost_id` | the fixed cost, in `fixed_costs.csv` |
| `fixed_cost` | the fixed cost's name |
| `linked_at` | when it was linked (UTC) |

## own_ibans.csv

The IBANs of the owner that have no account in the dashboard (issue #234), entered by hand so that a move to or from one is recognised as a
transfer. One row per entry, as stored. Added at the end of the zip, after `debt_fixed_costs.csv`, so every earlier entry is unchanged and the
contract stays at version 1. Ordered by `id`. A file with no rows is still there, holding the header line only. Whether an account in the dashboard
has the same IBAN now is not a column (it is worked out by the reader, from `accounts.csv`).

| Column | Content |
|---|---|
| `id` | the entry's number |
| `iban` | the IBAN, compact upper case (text) |
| `name` | what a transfer to or from it shows (text) |
| `scope` | `private` or `business` |
| `created_at` | when the owner entered it (UTC) |

## no_category_marks.csv

The transactions the owner marked "No category (rules leave it alone)" by hand (issue #256), one row per mark, as stored. A marked transaction has
an empty `category` in `transactions.csv`; this file says that the owner chose that, as opposed to no rule having matched. Added at the end of the zip,
after `own_ibans.csv`. Ordered by `transaction_id`. A file with no rows is still there, holding the header line only.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `set_at` | when the owner marked it (UTC) |

## income_pauses.csv

The stretches of months in which the owner paused a repeating income source (issue #168): in them the source expects nothing, while what arrives from
its payer still counts for it. One row per stretch, ordered by `source_id` then `from_month`. Added at the end of the zip, after
`no_category_marks.csv`, so the first 45 entries are unchanged and the contract stays at version 1. A file with no rows is still there, holding the
header line only.

| Column | Content |
|---|---|
| `id` | the stretch's number |
| `source_id` | the income source, in `income_sources.csv` |
| `source` | its name |
| `from_month` | the first month it expects nothing (the month it was paused in), `yyyy-MM` |
| `until_month` | the first month it expects again (the month it was resumed in); empty while it is still paused |
| `created_at` | when it was paused (UTC) |

## income_proposals.csv

Every stored proposal of an income source (issue #167), also one that is hidden now because an income source or a rejection covers it. Added at
the end of the zip, after `income_pauses.csv`, so the first 46 entries are unchanged and the contract stays at version 1. A proposal is detected
from the incoming transactions; each detection brings its amount, rhythm and dates up to date, so `latest_booked` dates the amount, while
`detected_at` says when the proposal was first stored. A file with no rows is still there, holding the header line only.

| Column | Content |
|---|---|
| `id` | the proposal's number |
| `name` | the name it was given (the payer) |
| `counterparty` | who paid; may be empty |
| `counterparty_iban` | the IBAN of who paid; may be empty |
| `amount` | the amount of the newest payment, decimal amount, positive |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `rhythm` | how often it repeats (for example `monthly`, `yearly`) |
| `first_due` | the booking date of the newest payment of the run (the day it would be due) |
| `latest_booked` | the booking date of the newest payment |
| `detected_at` | when the proposal was first stored (UTC); the other columns follow the newest detection |

## income_proposal_charges.csv

The payments each income proposal rests on. Ordered by `proposal_id` then `transaction_id`.

| Column | Content |
|---|---|
| `proposal_id` | the proposal, in `income_proposals.csv` |
| `transaction_id` | the payment, in `transactions.csv` |

## income_rejections.csv

What the owner said is not an income source ("not an income source"). This is the owner's own data (hard rule 10); the backup holds it too.

| Column | Content |
|---|---|
| `id` | the rejection's number |
| `name` | the name of the proposal that was rejected |
| `counterparty_iban` | its IBAN; may be empty |
| `amount` | its amount, decimal amount |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `rejected_at` | when it was rejected (UTC) |

## business_fixed_costs.csv

The business fixed costs the bookkeeping tool last told (issue #175, `docs/contracts/business-fixed-costs-source.md`): the list of its newest valid
answer, as it is stored. They are shown only and are part of no figure; they are not the owner's own business fixed costs in `fixed_costs.csv`.
Added at the end of the zip, after `income_rejections.csv`, so the first 49 entries are unchanged and the contract stays at version 1. Ordered by
`source_ref`. Every row carries the moment of the answer it comes from (`as_of`), so no amount is without its age. Nothing is stored until a
valid answer has come, and a valid empty list empties the file: then it holds the header line only, as every file with no rows does.

| Column | Content |
|---|---|
| `source_ref` | the tool's own identifier of the cost; text, so guarded like a name |
| `name` | what the tool calls it |
| `amount` | the amount of one charge, decimal amount, 0 or more |
| `amount_cents` | the same in whole cents |
| `currency` | the currency of the installation, `EUR` by default |
| `rhythm` | how often it is charged: `monthly`, `two_monthly`, `quarterly`, `half_yearly` or `yearly` |
| `next_due` | the date of the next charge the tool has not seen paid |
| `counterparty` | who is paid, as the tool knows it; may be empty |
| `as_of` | when the tool's books were last brought up to date, from the answer these rows come from (UTC); the same in every row |

## investment_flow_rejections.csv

The transfers the owner said are no deposit or withdrawal of an investment account (issue #279), one
row per transfer, as stored. A transfer between an investment account and another own account is
proposed as a deposit or withdrawal; "not a deposit or withdrawal" is kept here so it is not proposed
again. Ordered by `transaction_id`.

| Column | Content |
|---|---|
| `transaction_id` | the transaction, in `transactions.csv` |
| `rejected_at` | when the owner said so (UTC) |

## automation_settings.csv

What the owner chose about what happens by itself: exactly one row, always present. An empty value means the owner set nothing and the setting of the
installation applies. Added at the end of the zip, so every earlier entry is unchanged and the contract stays at version 1.

| Column | Content |
|---|---|
| `sync_time` | the time of the daily update, `HH:mm` in the time zone of the application |
| `current_days` | after how many days the balance of a current account counts as out of date |
| `savings_days` | the same for a savings account |
| `investment_days` | the same for an investment account |
| `debt_days` | the same for a debt |
| `bank_sync_hours` | after how many hours without a successful update a linked bank account counts as out of date |
| `spending_warning` | when a category counts as well above its usual: `fewer`, `normal` (the default) or `more` |
| `file_after` | after how many equal choices in a row a payment to that payee is filed without asking: `1`, `2` (the default) or `3`; `0` is never |
| `changed_at` | when the owner last saved one of them (UTC); empty until the first save |
| `backup_every` | how often the app makes a backup by itself: `week` (the default), `day` or `off` |
| `backup_keep` | how many of those are kept |
| `backup_folder` | the folder they are written to; empty for the folder `backups` in the data folder |
