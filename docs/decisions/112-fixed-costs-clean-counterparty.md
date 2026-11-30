# 112: fixed-cost detection and matching on the clean counterparty

Follows #81. `FixedCostProposalService` and `FixedCostService.windowCharges` now read the clean counterparty and IBAN as well as the
delivered ones, so card payments (merchant only in the description) and transfers whose IBAN is only in the text are proposed and
matched, and "X via processor" groups with "X".

## What a row's clean values are

When `clean_version` is not null: `clean_counterparty` and `clean_counterparty_iban`; a clean value that is empty falls back to the
delivered one. When it is null (not derived yet, an older backup restored) only the delivered values count, and stale clean columns are
ignored. #81 says a delivered value always beats one found in the text, so clean only adds to or tidies the delivered values.

## Detection

- Group by scope, then the clean IBAN, else the clean name key. The `group_key` format is unchanged (`scope|i|IBAN`, `scope|n|namekey`).
- Where clean equals delivered (most rows) the key is unchanged and the proposal keeps its id. Where it differs, the old proposal is
  deleted and a new one with a new id is stored at the next `detect()`. Proposals are derived data and nothing refers to their id, so
  this is allowed.
- A proposal's name, `counterparty_name` and `name_key` are the newest charge's clean name; `counterparty_iban` is the group's clean
  IBAN. The add form is therefore prefilled with clean values.
- A group collects the clean and the delivered name keys of all its charges (`Group.nameKeys`).

## One rule for "this owner entry is this counterparty" (hard rule 10)

Fixed costs and rejections hold what the owner confirmed, as delivered. They are not rewritten. Instead:

- an entry with an IBAN matches a group or proposal with the equal compacted IBAN;
- an entry without an IBAN matches when its non-empty name key is among the group's name keys, whether or not the group has an IBAN.

For rejections this **widens** the old rule, which needed the group to have no IBAN either. Without it a rejection made before this
change (delivered name, no IBAN) would stop hiding its proposal once the group is keyed on an IBAN found in the text. The amount
tolerance is unchanged (`ReservationService.amountClose`).

At read time (`proposals()`) the name keys of a stored proposal are its `name_key` plus the delivered and clean names of the
transactions of its run, read in one query. So a fixed cost typed by hand with the delivered name hides a proposal stored under the
clean name at once. No new column, no migration.

Trade-off: a group's name keys include every delivered name, not only the clean one. If a delivered name is generic (a payment
processor that several merchants share), a fixed cost or a rejection under that name hides every group that has a charge delivered
under it. That is the price of keeping old owner entries working without rewriting them; the owner can still add the fixed cost by hand.

## Matching

`windowCharges` stays the one place that says which transactions are a counterparty's. With an IBAN: the delivered or the clean IBAN
equals it. Without: the delivered or the clean normalised name equals the cost's. An empty name never matches (it used to match rows
without a name). Clean values count only when `clean_version` is not null.

## Known limits (found in the own review)

- A name-only rejection or fixed cost made from a proposal holds the clean name of that day. A later `CleanText.VERSION` that tidies the
  name differently stops it matching the delivered and the new clean name; the proposal may show again. Nothing stored is lost. See #165.
- The read-time check (`proposals()`) uses the names of the charges of the run; detection uses all charges of the look-back window. A
  fixed cost typed by hand under a delivered name found only on an older charge hides the proposal at the next `detect()`.
- A bank sync runs `matchPayments()` before the re-derive, so a charge matched only through its clean values is linked one sync late: #178.

## Left out

Re-keying stored rejections and fixed costs to clean values (#165); a `detect()` after the start-up re-derive when `CleanText.VERSION`
rises (#166); truncated names (#113); the raw record (#114).

## Check after deploy

Card subscriptions now show up as proposals, and the "Not a fixed cost" list still hides what was rejected before.
