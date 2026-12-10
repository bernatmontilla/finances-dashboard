# 625: The after-tax fetch list says which fetches were made from an earlier source

Built from issue #625 on top of `45-after-tax-source-change.md`, as part of bundle #643. Release level: minor.

## What it does

After the after-tax address changes (scheme, host or path), the *Latest fetches* list in Settings marks every fetch that was made from the earlier
address with *from the previous source*. Fetches of the current address carry no mark. The address and the fingerprint are never shown.

## Decisions

- **Same fingerprint as the values.** `after_tax_fetch.source_fingerprint` (migration `V59`, SQL, nullable) takes the fingerprint of #45
  (`AfterTaxClient.sourceFingerprint()`), stamped when the fetch is recorded (`AfterTaxStore.insertFetch(row, fingerprint)`); a failed fetch is stamped
  too, because the record says where the fetch went.
- **Worked out on read, not stored.** `AfterTaxFetchRow.earlierSource` is true when the stored fingerprint differs from the current one. Null reads as the current source, as
  for the values, so an old record is not marked by mistake and the claim at start (`claimUnmarked`) and the first fetch can run in either order. With no address nothing is marked.
- **"Same source, keep the history" stamps the fetch records too**, in the same transaction as the values: after that answer the old fetches are this source's and are no longer marked.
- **Nothing is deleted.** "Remove the old history" still deletes only set-apart values and their lines (#45: `after_tax_fetch` is not touched); the fetch records stay with their
  mark until the list's 100-row limit drops them. A fetch record is a log, not history of values.
- **Not exported, not in a notification.** There is no export of fetch records, and the fingerprint is not added to any file, so no contract changes.
- **The mark is text**, a muted note on the row, never colour alone.
- **Records from before the upgrade** carry no fingerprint and read as the current source. If the address already changed before the upgrade, they are stamped with the new one at the first start (the same assumption as #45 for values).

## What stays as it was

The after-tax contract, the data export, migrations V1 to V58, the backup format (an older backup restores; its fetch records are stamped at the first start with an address), the configuration property names.

## Left out

The same marks for the private-expenses and business-fixed-costs fetch lists: they belong to #626, which is waiting for the owner's answer on what a changed address means for expenses.
