# 459: counterparty and account name in fixed-cost and goal notifications

Part of the M7 notifications bundle (#546). Decision 321 left these names out ("never a counterparty or an account name, also with the switch
on"); `docs/product/PRODUCT.md` *Notifications* and `arch-notifications-ntfy.md` always allowed them with *include amounts and names*, so this
part brings the messages in line with the product text. Checked first: no wording there forbids it; a person's name and an IBAN stay out.

## What changed

- **With the switch on only**, a sentence is added to the messages that already add amounts and names:
  - a fixed cost's price change: *The charge is from {counterparty}.*
  - a fixed cost that did not arrive: *It is expected from {counterparty}.*
  - a goal under water and a goal past its target date (#458): *The account is {account name}.* (the account the goal sits on)
- **With the switch off nothing changes**: no counterparty, no account name. The titles are the same in both modes.
- **Left out when missing or IBAN-shaped.** A fixed cost without a counterparty adds nothing. A name that looks like an IBAN (some banks give an
  IBAN as the counterparty's name, and an account name can be typed as one) is dropped from the message and the rest is sent. Otherwise the IBAN
  guard in `NotificationService.send` (hard rule 7) would refuse the whole message, and the daily run would fail on it every day.
  `NotificationMessages.named` does this, using the guard's own `looksLikeIban`.
- **Facts.** The records of `FixedCostGoalNotifier` carry the name: `PriceChange` and `MissingCharge` the fixed cost's `counterpartyName`, `Goal` and
  `PastDateGoal` the account's name. `FixedCostGoalFacts` reads them from the flag's fixed cost and from `AccountGoals.account()`.

## Assumptions

- The counterparty is sent as stored (the bank's name for it, as the fixed costs page shows it). A counterparty that is a private person cannot be
  told from a shop; the owner chooses this with the switch, which Settings already says covers counterparties and which it warns about when the
  ntfy host is not on the private network. The notification text says nothing about the holder of an account, and the account's *holder* is never
  read.
- Other kinds are unchanged: the budget, free-to-spend, forecast, digest and data-problem messages have no counterparty, and the consent and
  source messages already named accounts with the switch on (#319).

## Contracts (hard rule 4)

No migration, export or backup change. Existing tests changed with the spec, not loosened: the builders' signatures and the expected on-texts in
`NotificationPrivacyTest` and `FixedCostGoalNotifierTest`; the off-texts and the "no person, no IBAN" checks are the same.
