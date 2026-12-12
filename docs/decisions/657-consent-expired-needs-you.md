# #657: an expired consent is a Needs you item

- `FreshnessService.expiredConsents()` lists the consents that have ended (status not authorised, past their date, or without their session
  file: the same `ended` that already makes the accounts stale) and still feed an account that is not archived. A consent that was renewed
  has no linked account any more (the renewal moves them), so it is not listed. `expiringConsents` and `expiredConsents` share one test of
  "feeds an account in use".
- The overview shows one *Needs you* item per such consent, before the one for a consent that ends soon: "The consent for {bank} has
  expired. Its accounts keep their history, but no new data comes in until you renew it." and the same *Renew* button (a POST to the
  renew endpoint, which accepts any consent). It names the bank, which the page already shows for a consent that ends soon, and no account
  name, amount or date. A consent that has ended counts as something that needs you, so "Nothing needs you" is not shown beside it.
- No notification is added: the owner asked for the overview item only.
