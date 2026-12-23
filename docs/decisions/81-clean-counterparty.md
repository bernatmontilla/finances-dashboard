# 81: clean counterparty, IBAN and description

Banks deliver raw text. Card payments have no counterparty (the merchant sits in the description), transfers repeat
labelled fields in the description, and some names carry the payment processor. This adds a **clean** counterparty,
counterparty IBAN and description next to the delivered fields, which are never changed (hard rule 10).

## Storage and identity

- Columns on `transactions` (V14): `clean_counterparty`, `clean_counterparty_iban`, `clean_description`, `clean_pattern`,
  `clean_version`. Null `clean_version` means "not derived": the pages show the delivered fields (`Transaction.shownCounterparty()`
  and `shownDescription()`). Columns, not a side table, so the deletion of pending rows in `deliverFromBank` needs no extra step.
- Only `TransactionService.storeOne` (insert, and update when a delivered field changed) and `CleaningService` write them. The
  fingerprint, `Fields` equality, the reference and the occurrence do not read them; a delivery of the same data stores nothing
  twice and a "known" delivery does not rewrite them. No owner table is written.
- V14 adds the columns only, no backfill in SQL or Java inside the migration. An older backup restores with nulls there.

## The patterns (`CleanText`, pure code, version `CleanText.VERSION`)

`derive` works on the description with whitespace collapsed; the first pattern whose anchor matches wins.

| Pattern | Anchor | Counterparty | IBAN | Description |
|---|---|---|---|---|
| `card` | starts `BEA` + `,` or space, contains `NR:` | text between prefix and `NR:`, after the first `*` if any | delivered | empty |
| `cash` | same shape, prefix `GEA` | same | delivered | empty |
| `sepa-labelled` | starts `SEPA ` and has `Naam:` or `Omschrijving:` | `Naam:` | `IBAN:` | `Omschrijving:` (empty if absent) |
| `sepa-slash` | starts `/TRTP/` | `/NAME/` | `/IBAN/` | `/REMI/` (empty if absent) |
| `none` | nothing matched | delivered | delivered | delivered |

The Spanish patterns (`es-card`, `es-transfer`, `es-debit`) are in `spanish-bank-texts.md`.

Labels of `sepa-labelled`: `IBAN:`, `BIC:`, `Naam:`, `Omschrijving:`, `Kenmerk:`, `Machtiging:`, `Incassant:`; a value runs to the
next label, so the order does not matter. One pattern covers transfers, iDEAL and direct debits (`SEPA Overboeking`,
`SEPA iDEAL`, `SEPA Incasso ...`). Fictional examples, each a test in `CleanTextTest`:

- `BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234` -> Corner Grocery, no description
- `GEA, Example Bank NR:XX654321, ...` -> Example Bank (the operator text; no fixed "cash" label, which would need a mapping on every page)
- `SEPA Overboeking IBAN: NL10SHOP0000000101 BIC: XMPLNL2A Naam: Example Landlord Omschrijving: Rent January Kenmerk: NOTPROVIDED`
  -> Example Landlord, `NL10SHOP0000000101`, Rent January
- `/TRTP/SEPA OVERBOEKING/IBAN/.../NAME/Example Landlord/REMI/Rent January/EREF/NOTPROVIDED` -> the same

## When unsure, keep the delivered text

- A delivered counterparty or IBAN always beats one found in the text. A found IBAN is used only when `AccountService.isValidIban`
  accepts it (format only, not mod-97).
- A card or cash text whose merchant is missing or shorter than two characters, or that has no `NR:`, is `none` as a whole.
- An empty `Naam:`, or a missing label, leaves that field as delivered. Description of a recognised pattern is what the label says,
  never the delivered full text: that text is the labelled noise this removes; it stays under "As delivered".
- "`<name> via <processor>`" (lower case 'via' only, so "Pizza Via Roma" stays) becomes `<name>` when `<name>` has at least two characters. This also applies to a delivered name, in every
  pattern (the `pattern` column says which pattern read the description).
- Truncated names are left as they are: repairing them needs a lookup or a merge (filed as a separate issue).

## Deriving: `CleaningService`

`rederive()` loops over rows with `clean_version is null or < CleanText.VERSION`, by id, `BATCH_SIZE` (500) at a time, each batch in its
own short write transaction whose first statement is a write; the update is guarded by the version, so a row a delivery rewrote in the
meantime is skipped. It runs once at start-up on its own daemon thread (`ApplicationReadyEvent`), and after each sync and import next to
`proposals.detect()`, in its own try. Raising `CleanText.VERSION` re-derives everything, which is how better patterns arrive. No setting
and no property. It logs a count, and a failure by class name only (hard rule 11).

## Pages

The transactions pages show the clean values. Where the delivered counterparty or description differs, a `<details>` "As delivered"
holds them (no script; it opens on tap or with the keyboard, and wraps at 360 px). The reservation close page lists candidates by the
clean values, without the `<details>` (it sits inside a radio label).

## Left out on purpose

- Fixed-cost detection and matching used the delivered fields; done in #112 (`112-fixed-costs-clean-counterparty.md`), where it is
  explained how proposal ids, rejections and confirmed fixed costs stay right.
- Truncated names (#113). Showing the `raw` record (#114).
- Tests: `BackupServiceTest` and `SettingsBackupPagesTest` expect schema version 14, which follows from the added migration.
