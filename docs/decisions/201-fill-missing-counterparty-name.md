# #201 Fill in a missing counterparty name from the same IBAN

Part of the M7 bundle #548. Left out of #113 (cut-off names). Filling, not repairing.

- In the repair pass (`CleaningService.repairTruncated`, rule in `TruncatedNames`) a row that has no
  counterparty name at all, after the pure derivation (a card payment's merchant read from the text
  already counts as a name), takes the name of its IBAN: the group of one IBAN is looked at once the
  cut-off names are made whole, and when it has **exactly one** name, that name (the text of its
  newest row) is given. No name, or two or more different names, means the IBAN does not say who it is
  and the row stays without one. A row without an IBAN is never filled. Local only: no lookup.
- It writes only `clean_counterparty`, like the repair of #113, bound to what the row was read
  with; delivered fields, the raw record and everything the owner entered are untouched, and the rows
  the category rules read are set back for the rules the same way (`rules_checked = 0`).
- It is undone like a repair: when the evidence goes (the other rows are deleted) or a second name
  arrives, the next pass puts `clean_counterparty` back to null. `repairGroup` therefore plans a write
  whenever the target differs from the stored clean name, a null target included.
- A blank name (spaces only) counts as no name.
- Existing assertion changed on purpose (the spec changes that behaviour, hard rule 3):
  `TruncatedNamesTest.aMissingOrBlankNameIsNeverRepaired…` expected a nameless row to stay nameless
  next to a row with a name; it now takes that name. A nameless row is still never evidence for
  others.
