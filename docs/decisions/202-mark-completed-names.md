# #202 Mark repaired counterparty names (name completed)

Part of the M7 bundle #548. Left out of #113; the names it marks are the repairs of #113 and the fills of #201.

- **No stored mark.** `Transaction.nameCompleted()` is true when the clean counterparty is not what the
  pure derivation of the delivered fields gives (`CleanText.derive`, compared the way the repair
  compares names: case and spacing ignored). So it is true exactly while a repair or a fill is in
  force, never for a mere cleaning (a merchant read from a card text is a derivation, not a
  completion), and it goes by itself when the repair is undone. Nothing is added to the database.
  After a new `CleanText.VERSION` and before the start-up pass has derived a row again, an older
  derivation could show a mark for a moment; the pass removes it.
- **Where.** A muted *name completed* next to the counterparty in the table of `/transactions` and in
  the list of an account's page, and one sentence under the title on the page of the transaction that
  says it was completed from other transactions of the same IBAN and that the name as delivered is
  under *As delivered*. A word, never colour alone; the "As delivered" fold stays as it was (for a
  filled row it holds the description only, as the delivered name is empty).
