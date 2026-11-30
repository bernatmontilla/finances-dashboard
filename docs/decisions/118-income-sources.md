# 118: income sources (slice 1: by hand, expected against received)

## What was decided

- **Storage follows the #22, #88 and #96 split.** What the owner enters or decides is stored: `income_source` (name, kind, and for a
  repeating one amount, rhythm, first date and optional end date; the payer as an IBAN or a name), `income_expected` (an irregular
  source's expected amount for a month) and `income_choice` (the owner's word about one transaction: a source and a month, or no source).
  What was **received** is never stored: `IncomeService.month` works it out on read from booked incoming transactions, so a sync, an
  import, a restore of the same data and a migration have nothing to write and nothing to lose (hard rule 10). The backup is the whole
  database file: the three tables are in it with no format change, and an older backup migrates to V19 with empty tables. V19 only adds.
- **Only `IncomeService` writes these tables.** The check constraints keep the two kinds apart (a repeating source has amount, rhythm and
  first date; an irregular one has none of them and no end date).
- **No scope column.** Income sources are private only; business income is not part of this slice.
- **What counts as income:** booked, incoming (`amount_cents > 0`), `t.is_transfer = 0`, on an account of scope private (archived accounts
  and every kind of account included). Pending rows are left out because a bank sync can delete them, so a choice only ever names a booked
  row. `deliverFromBank` deletes pending rows only, so the foreign key from `income_choice` never blocks it (no `on delete` action, as in V9
  and V11).
- **A business payment to the owner needs no special case.** `docs/decisions/96-transfers.md` already says business to private is not a
  transfer, so such a row is ordinary incoming money on the private account: other income until linked, and linkable to an irregular
  source. The issue text called it an own-account transfer; the outcome it asks for (it can be linked to an irregular source) is the same.
  A row the owner marked as a transfer by hand stays out.
- **The payer is matched like a fixed cost's counterparty:** by the delivered `counterparty_iban` (compacted, upper case) when the source
  has an IBAN, else by the normalised delivered `counterparty_name`; an IBAN match beats a name match. The delivered fields are used, not
  the `clean_*` ones, because fixed-cost matching and detection identify a counterparty that way and slice 2 reuses that detector.
  Two sources cannot have the same payer (`PAYER_TAKEN`), so one row never matches two sources.
- **The amount is not part of payer matching.** A subsidy that rises still counts as received, and the difference column shows the
  change; with an amount tolerance (as `ReservationService.amountClose` gives fixed costs) the row would drop out of its source and into
  other income, which hides exactly what this page is for. So no tolerance is used here.
- **Which month a row counts for** (`IncomeAttribution`, pure): the owner's choice first; else, for a repeating source, the month of the
  expected date within `FixedCostService.MATCH_DAYS` (7, both ends included) of the booking date, looking at the booking month and the
  month before and after (the closest date wins, then the earlier); else the booking month. An irregular source counts the booking
  month. This is what lets a payment due on the 28th and booked on the 2nd belong to the month it was meant for. The thresholds are
  the fixed costs' own: no second set.
- **Expected per month:** a repeating source is expected where `ChargeSchedule.chargeIn(month)` has a date (it stops after the end date);
  an irregular one where the owner entered an amount. "Nothing expected" adds 0 to the totals. Difference = received minus expected.
- **Hand actions** write `income_choice` only: *link* (a source and the booking month, the one before or the one after), *not income of
  this source* (stores "no source": the payer can no longer take the row back) and *let the dashboard decide* (deletes the choice). The
  first link of a row to a source that has no payer gives the source the row's payer (its IBAN, else its name as delivered) unless another
  source already has that payer. That is how the next payment of the same payer counts by itself ("by payer once linked").
- **Reading a month** is one streamed query over the booked incoming rows of the private accounts from the first day of the month before
  to the last day of the month after; only what is attributed to the asked month is kept. Months are calendar months in the application's
  zone (`accounts.today()`); booking dates are plain dates.
- **Age (hard rule 9):** the page shows when transactions were last delivered to the private accounts in use (the oldest of them) and
  the stale mark of the first stale one, as the fixed costs page does, through the same `FixedCostBasis` shape and view helpers.
- **Nothing is logged, and a refusal names a reason only** (hard rule 11).

## Left out (own issues)

Proposing repeating sources from incoming transactions (#167; it should generalise `RepeatingCharges` rather than add a second
detector), pausing a source (#168), a year view (#169), and keeping the #117 private-expenses account out of income (#170).
