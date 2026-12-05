# 204: a cut-off counterparty name in the demo data

Part of the demo bundle #556 (left out of #113).

- One row of the **business** account (25.00, 11 days back, *Business phone*) is delivered as `Example Telec` with the IBAN of Example Telecom. The repair of decision 113 needs a
  longer name on another row with the same IBAN, and the three private Telecom rows have it. A business row on purpose: the private Telecom fixed cost matches and flags private
  rows only, so an extra private payment of that company would have changed what the fixed costs page and its notifications show (#461).
- The repair runs in `CleaningService.rederive()`, which a sync and an import call after storing and `deliver` does not: the fill calls it once after the deliveries, then
  `transfers.recognise()`, the order of the start-up pass. The page shows *Example Telecom* and *As delivered* keeps `Example Telec`.
- `Example Telec` is a prefix of a name of the fictional table, so it is added to `DemoData.NAMES` as `CUT_OFF_NAME`; the guard test over every stored name keeps its meaning.
