# 406: a notification that looks like it holds an IBAN is refused

Hard rule 7: a notification never carries an IBAN, in any mode. Labels the owner typed (category,
budget, savings goal) are sent as typed, so the rule is enforced at runtime too, in
`NotificationService.attempt`, after the configured, kind, switched-on and already-sent checks and
before `client.send`.

- **What is checked:** title, text and page path (all three leave the machine; the path is the
  `Click` header).
- **Shape only:** upper-cased text; two letters, two digits, then 11 to 30 letters or digits,
  compact or in groups of four with single spaces. At least seven digits after the check digits,
  so words stay out. No word boundaries (a glued IBAN is caught), no mod-97 checksum (a mistyped
  IBAN is still an IBAN; the fictional ones fail it). When in doubt, refuse.
- **Refusal:** `Outcome.FAILED`, one failed attempt with reason `iban` and no status, nothing in
  `notification_sent` (so it is tried and refused again next time). Settings shows the reason with
  the stale mark. The log line holds the kind and `iban`, never the title or the match.
- **Not in `NotificationMessage`:** refusing there would throw in the caller's builder, before `send`.
- `NotificationPrivacyTest.IBAN_SHAPE` is unchanged: that test keeps its own independent check.
- Left out: refusing a person's name at runtime (no reliable pattern); naming the label that caused
  the refusal (it would put content in the attempt record, hard rule 11).
