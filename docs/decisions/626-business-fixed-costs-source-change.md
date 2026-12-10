# 626: The business-fixed-costs source address changes

Built from issue #626 on top of `45-after-tax-source-change.md`, `625-fetch-list-source.md` and `175-business-fixed-costs.md`. Release level: minor.

## What it does

When `finances.outbound.business-fixed-costs.url` changes its scheme, host or path, the stored list of business fixed costs is *set apart*: the fixed
costs page and *Still to come* on the overview show none of it, it has no age and nothing is stale for it. Settings > Business fixed costs source,
the fixed costs page and the Needs you card say so (the count and the date of the answer it came from). The owner can answer *Same source, keep the
list*; otherwise the new source's first valid answer replaces the list, as every answer already does. The fetch list marks fetches made from the earlier
address *from the previous source*. No notification is sent (as for #45).

## Decisions

- **One rule of "which source".** `finances.outbound.SourceFingerprint.of(URI)` holds the rule of #45 (SHA-256 of scheme, host and path; port, user info, query
  and fragment are not part of it). `AfterTaxClient.sourceFingerprint()` delegates to it, so the two sources can never drift apart; `AfterTaxSourceFingerprintTest`
  is unchanged. This is not a shared transport class (decision 175 keeps the transports as copies): the identity of a source is one rule.
- **One stamp for the whole list.** The list is one answer that replaces the last, so `business_fixed_costs_state.source_fingerprint` (migration `V62`, SQL,
  nullable) says where the list came from; `business_fixed_cost` rows get no stamp. `replaceAll` and `setAppliedAsOf` write the current fingerprint together.
- **Set apart** = the state row's fingerprint is not null and differs from the configured one. Null reads as the current source, so the claim at start and the
  first fetch can run in either order. With no address nothing is set apart. The filter is in `BusinessFixedCostsStore` only (`costs`, `appliedAsOf`), so the
  summary, the block, the overview's *Still to come*, the age and `standing()` follow with no change of their own.
- **The new source's first answer replaces it, whatever its `as_of`.** The "older than what was applied" check compares with the current source's
  `applied_as_of` only; a set-apart list has none, so its answer is not recorded as an older one. A later older answer of the same source still is.
- **Claim.** `claimUnmarked()` stamps the unstamped state and fetch rows with the current fingerprint: on `ApplicationReadyEvent` (a listener, no thread of its
  own, decision 510 holds) and after a restore or an undo in `SettingsController`. Without an address it does nothing; a failure is logged with the class name only.
- **Same source.** `POST /settings/business-fixed-costs/old-list/keep` stamps the state row and the set-apart fetch rows with the current fingerprint in one
  transaction. Idempotent, no confirm page (nothing is deleted either way), redirects to Settings.
- **No "remove" button.** The set-apart rows hold nothing the owner entered and the next valid answer replaces them (decision 175), so there is nothing to ask.
- **Fetch marks** as #625: `insertFetch(row, fingerprint)` stamps every fetch, a failed one too; `BusinessFixedCostsFetchRow.earlierSource` is worked out on read, never stored.
  An unstamped record (from before `V62`) reads as the current source.
- **Notice.** Count and local date (clock zone) of the set-apart answer; an empty list has its own wording. The fixed costs page gets the business group even
  when the owner entered no business fixed cost of their own, so the notice has somewhere to sit. The overview's Needs you card counts it as an item.
- **Not exported, not in a notification, never logged**: the fingerprint and the address. One INFO line says the source was kept as the same one.

## Assumptions

- Applying #45 to a source whose answer replaces the whole list means "set apart until the owner says same source, or until the new source answers": there is no history to keep or delete.
- The migration is `V62`: the spec reserved `V60`, which #679 merged first, then `V61` went to #680. Other open pull requests of the round may still hold `V60` or `V61`; whichever merges second fails CI on the duplicate and takes the next free number. A number far above the newest one would instead fail at deploy if a lower one merged after it (Flyway runs with `outOfOrder` off).
- `FakeBusinessFixedCostsSource` (test support) got `alias(path)`, as `FakeAfterTaxSource` has. Two existing tests are untouched: `BusinessFixedCostsFetchRow` keeps its nine-argument
  constructor and `BusinessFixedCostsStore.insertFetch(row)` stays as an unstamped insert.

## What stays as it was

The business-fixed-costs contract, the data export (these costs are not in it), the backup format (an older backup restores; its list is claimed by the current address),
migrations up to `V59`, the configuration property names.

## Left out

The private-expenses source: issue #681 (it needs the owner's answers first, because its rows carry what the owner entered).
