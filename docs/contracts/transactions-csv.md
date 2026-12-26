# Contract: transactions CSV (version 1)

The transactions page can export what it lists, with its search and filters applied, as one CSV
file for a spreadsheet or another tool. This file describes that format.

This file is a public interface (`AGENTS.md`, hard rule 4): change it only backwards-compatibly.
Columns are only ever **added at the end**; a column is never renamed, reordered, removed or
given another meaning. Anything else needs a version 2 next to this one.

## The file

- One row per transaction, **pending ones included**, in the order of the page: newest booking date
  first, then the most recently stored first.
- UTF-8, **with a byte-order mark** at the start (so a spreadsheet reads accents right; a tool that
  does not want it strips the first three bytes).
- Comma separated, lines end with CRLF, the first line is the header with the column names below.
- RFC 4180 quoting: a field with a comma, a double quote, a CR or an LF is wrapped in double quotes
  and its quotes are doubled. A note can contain line breaks inside its quotes.
- **Formula guard**: a text field that starts with `=`, `+`, `-`, `@`, a tab or a CR is written with
  a single `'` in front, so a spreadsheet shows it as text and never runs it. Only text columns are
  guarded; `id`, `booking_date`, `value_date`, `amount` and `amount_cents` are written as they are,
  so `-12.34` stays a number.
- Amounts are euros as a decimal with a point and two decimals (`-1234.56`, no grouping, no
  symbol), next to the exact whole cents. The currency is the one of the installation, the same on every row: `EUR` unless the owner chose another one. Dates are ISO
  `yyyy-MM-dd`.
- An empty result is the header line only.

## Columns, in order

| Column | Content |
|---|---|
| `id` | the transaction's number in this installation |
| `booking_date` | the booking day |
| `value_date` | the value day; empty when the source gave none |
| `account` | the account's name |
| `scope` | `private` or `business` |
| `status` | `booked` or `pending` |
| `amount` | decimal euros, negative for money out, e.g. `-12.34` |
| `amount_cents` | the same in whole cents, e.g. `-1234` |
| `currency` | the currency of the installation (ISO 4217), `EUR` by default |
| `counterparty` | the clean counterparty (the delivered one for a row not yet cleaned); may be empty |
| `counterparty_iban` | the clean counterparty IBAN, else the delivered one; may be empty |
| `description` | the clean description (the delivered one for a row not yet cleaned) |
| `category` | the category's name; empty when none, for a split transaction and for a transfer |
| `split_parts` | empty unless the transaction is split; then each part as `<category>: <amount>`, joined by `; `, in order, e.g. `Groceries: -60.00; Energy: -40.00` |
| `transfer` | `yes` when it counts as a transfer between own accounts, else `no` |
| `note` | the owner's note; may be empty |
| `delivered_counterparty` | the counterparty exactly as the source delivered it |
| `delivered_description` | the description exactly as the source delivered it |
| `advances` | empty unless the split of the transaction has parts advanced for a person (issue #156); then each as `<person>: <amount>`, joined by `; `, in order, e.g. `Robin Example: -30.00; Alex Sample: -30.00` |
| `no_category_parts` | (written as it is, without the formula guard of the text columns: only digits, signs, points and `; ` can be in it) empty unless the split of the transaction has parts without a category (issue #258); then the amount of each, decimal euros with the sign of the transaction, joined by `; `, in order, e.g. `-12.00; -3.00` |
| `removed` | `yes` when the source stopped reporting this transaction and the dashboard keeps it anyway (a pending row that has a note, a removed private expense; issue #172), else `no`. The row is listed like any other, but it is not counted on the page |
| `debt` | the name of the debt account this transaction is a confirmed payment of (issue #561), as the owner confirmed it on the debt's page; empty when it is not linked to a debt. A text column, with the formula guard |

## Adding it up like the page

Sum `amount_cents` over the rows with `status` = `booked`, `transfer` = `no` and `removed` = `no` (a file without the `removed` column has none removed), separately for
amounts above zero (the page's *in*) and below zero (the page's *out*). Pending rows, removed rows and
transfers are listed but never counted, as on the page.

With a *category* filter the page counts only the parts of a split transaction that have that
category, while the file lists such a transaction whole: read the amounts of its parts from
`split_parts`. The parts are what the owner entered: when the bank later changed the
transaction's amount, they may no longer add up to `amount`.

`split_parts` lists only the parts that have a category. A part advanced for a person (issue #156) is in `advances` instead, so on such a row the
`split_parts` do not add up to `amount`: the advanced parts are the rest. An advanced part is not the owner's spending and is in no category.

`split_parts` does not list a part the owner chose "No category" for (issue #258) either: its amount is in `no_category_parts`. It is the owner's spending without a category, so on such a row `split_parts`, `no_category_parts` and `advances` together add up to `amount`.

## Example

```
id,booking_date,value_date,account,scope,status,amount,amount_cents,currency,counterparty,counterparty_iban,description,category,split_parts,transfer,note,delivered_counterparty,delivered_description,advances,no_category_parts,removed,debt
42,2026-10-10,,Everyday,private,booked,-12.34,-1234,EUR,Corner Grocery,NL10SHOP0000000101,Weekly groceries,Groceries,,no,,CORNER GROCERY,Weekly groceries,,,no,
```
