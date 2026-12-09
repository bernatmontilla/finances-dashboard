# 484: ending a fixed cost drops the links made by matching after the end date

Part of bundle #634 (M8). Left out of #375.

## Decision

The owner's choice (round 6, on the issue): links made by matching after the end date are dropped; links set by hand stay (hard rule 10).

- `FixedCostService.end` now drops, after it saves the end date, every link of the fixed cost whose month has no charge under the saved
  schedule (`schedule().chargeIn(month)` is empty: the charge of that month is after the end date). The payment is ordinary spending
  again and nothing marks it as the fixed cost's. The same one read and one delete as the clean-up of #184 and #375.
- **Stay:** a link the owner chose (`chosen_by_hand = 1`) and a link of a month the owner unticked (as for an edit, #22: dropping it would let
  its transaction match another fixed cost with the same counterparty). Ticks, unticks, skips and kept prices are never touched.
- **A charge on or before the end date** keeps its link (`endedOn` is the last day it may be charged); one the day after is dropped.
- **Resume** of an ended fixed cost already runs `matchPayments()`, which links the freed months again; nothing else was needed.
- **Pause** drops nothing: the issue names the end date, and a paused fixed cost keeps its schedule, so a month still has its charge
  once it runs again. Resume of a paused cost is unchanged.
- An ended fixed cost is never matched (`matchPayments` skips it) and is not edited, so a dropped link cannot come back by itself.

## Existing assertions

No existing assertion changed.

## Compatibility

No migration, no change to a contract, the backup or the data folder.
