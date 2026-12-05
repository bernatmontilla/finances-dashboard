# 45: The after-tax source address changes

Built from issue #45 on top of `18-after-tax-source.md` and `42-after-tax-history-chart.md`. The owner's answers are on the issue; this records how
they were built and what was assumed.

## What it does

When `finances.outbound.after-tax.url` changes its scheme, host or path, the values stored from the earlier address are *set apart*: they are not the
current value, not in the history or the charts, not in Business available and not in the "older than known" check. Settings > After-tax source, the
business build-up page and the Needs you card say how many were set apart and from which dates. The owner answers "Same source, keep the history" or
"Remove the old history" (a confirm page, then a POST). Until then the values stay in the database, backups and `after_tax_values.csv`, marked
`set_apart`. Business available shows "no value yet" until the new source answers. No notification is sent.

## Decisions

- **Fingerprint.** SHA-256, lower-case hex, of `scheme://host` plus the path (an empty path is `/`), scheme and host lower-cased, the path used exactly.
  The port, user info, query and fragment are not part of it (`AfterTaxClient.checked` already refuses the last three). It is stored in the new
  nullable column `after_tax_value.source_fingerprint` (migration `V56`, an SQL one so `BackupService.newestKnownMigration` sees it) and is never shown, exported or logged.
- **Current source.** A row whose fingerprint equals the client's, or is null. Null counts as current so the claim at start and the first fetch can run
  in either order. `AfterTaxService.claimUnmarked()` stamps null rows with the current fingerprint at every start with an address (`ApplicationReadyEvent`)
  and after `backups.restore` / `undoRestore` in `SettingsController`. With no address it does nothing and nothing is set apart (the headline already says "no source").
- **Where the filter is.** In `AfterTaxStore` only: `current`, `history` and `holds` take the fingerprint and leave set-apart rows out, so the headline,
  `standing`, `dailyHistory`, `dailyGross`, `dailyReserved`, the series and the `OLDER_THAN_KNOWN` / `sameAsCurrent` / `olderAndHeld` checks follow with no change of their own.
  An answer of the new source that equals a set-apart value is stored again: it is another source. `AfterTaxValue` is unchanged.
- **Same source.** One `update` stamping every set-apart row with the current fingerprint. Idempotent; the question is asked again only when the address changes again.
- **Remove.** One transaction deletes the `after_tax_reserved` lines of the set-apart rows, then the rows, at the moment of the POST. Nothing set apart (already
  removed, or "same source" chosen in between): nothing is deleted and the page says so. `after_tax_fetch` is not touched. Only Settings has the destructive
  form; the build-up page links to it. The GET confirm page shows the count and dates and changes nothing.
- **Notice.** Count and the local dates (clock zone) of the earliest and latest `as_of` of the set-apart values. One message for a range and one for a single date
  (one value, or several on the same day). The build-up page has a hidden `from=build-up`; any other `from` goes back to Settings.
- **Export.** `after_tax_values.csv` gets `set_apart` (`yes`/`no`) as its last column, so the contract stays at version 1. The file is filled from
  `AfterTaxService.everyValue()`, not `history()`. Set-apart rows and their lines stay in both files until removed. A database from before the column exports `no`.
- **Left alone.** `business_available_day` keeps its days: it records what the headline said on that day. `docs/contracts/after-tax-source.md` is unchanged.

## Assumptions

- Values stored while no address is configured are stamped at the first start that has one: the first start after the upgrade has nothing to compare against otherwise.
- A trailing slash is another path, and a port change is not a source change (the owner said scheme, host and path; a port change is #624).
- The fingerprint is not exported: the `set_apart` column carries what a reader needs.
- `FakeAfterTaxSource` (test support) got `alias(path)`, a second path it answers on, so a test can change the address of a running fake source.
- The existing `DataExportTest` test for after-tax values now mocks `AfterTaxService.everyValue()` instead of `history()`, because the export reads that method; its assertions are unchanged and `set_apart` is added.

## Left out

A port change as a change of source (#624), fingerprinting `after_tax_fetch` rows (#625), the same handling for the private-expenses and business-fixed-costs sources (#626), a ntfy message (the owner chose pages only).
