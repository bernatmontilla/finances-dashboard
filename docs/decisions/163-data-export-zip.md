# 163: export the other tables to one CSV zip

Follow-up of #103. Settings gets *Export to CSV* next to the backup: one zip, one CSV file per table
(`docs/contracts/data-export-csv.md`, version 1).

- **One new contract file**, added to `AGENTS.md` hard rule 4, instead of extending the transactions
  contract: it only makes the rule stricter. The files follow the transactions CSV's rules (BOM, CRLF,
  RFC 4180, formula guard on text only, `Money.plain()` next to whole cents).
- **`transactions.csv` is in the zip**, unfiltered, through `TransactionExport` unchanged: the issue
  says "the other tables", but `reservations.csv` refers to transaction ids and the product says
  "export of all data".
- **Stored columns only.** No reserved-so-far, still-to-come or current-month figure: such a figure is
  a dated calculation (hard rule 9) and the pages show it with its age. A reservation's anchor columns
  are there so a reader can work it out.
- **Archived accounts and the private-expenses account are included** (transactions name them).
- **Moments are UTC with `Z`**, as stored (hard rule 8). Yes/no flags are `yes`/`no`.
- **Every file is always in the zip**, empty ones with the header line only.
- **Reads:** balances in keyset batches of 200 (`AccountService.balanceBatch`, new `StoredBalance`,
  because `BalanceEntry` has no bank type or age); the other tables whole through their services
  (`ReservationService.all`, `FixedCostService.all`, existing `everyAccount`, `categories`, `rules`,
  `AfterTaxService.history`). Each table is its own read, no shared snapshot (same trade-off as #103).
- **Writing:** `ZipOutputStream` as `BackupService.write` does; nothing on disk, in `<data>/tmp/` or the
  log. A failure in the middle leaves a broken zip, never reported as success; there is no prepare step.
- **Web:** `POST /settings/export` (so `SameOriginFilter` covers it), `application/zip`, `no-store`,
  `finances-export-<today>.zip`.
- Left out, filed as issues: the other tables (#212 to #215), a command-line export (#216), one shared
  snapshot (#217). Import and other formats are not wanted.
