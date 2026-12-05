# 234: the own IBANs in the data export zip

## What and why

The own IBANs the owner entered by hand (#149, `own_iban`) are now `own_ibans.csv`, the 44th entry of the data export zip, after
`advance_settlements.csv`. Without them the zip could not tell why a move is a transfer when the other side is not an account.

## Decisions

- **One row per stored entry**, ordered by `id`: `id`, `iban`, `name`, `scope`, `created_at`. The IBAN and the name are text (formula guard).
- **"An account has this IBAN now" is not a column.** It is worked out on read (`OwnIban.isAccount`), the contract says no worked-out figure is a
  column, and `accounts.csv` holds the IBANs to compare. So `OwnIbanService.storedEntries()` reads the table as stored, next to `list()`.
- **Backwards compatible**: a new file at the end, no change to an earlier file; contract stays at version 1.
- **Pinned counts**: tests that pinned the number of entries (37) and the "Nth from the end" positions in `DataExportTest` follow the new count;
  no assertion was loosened, the spec adds an entry.

## Left out

#226 (hand pairs and rejections) is closed and already in the zip.
