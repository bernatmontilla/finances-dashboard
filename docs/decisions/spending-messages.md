# Messages about spending, and what a subscription costs a year

The second part of the six ideas the owner chose from comparable apps (the first is `everyday-spending.md`); there is no issue for them. The aim is
the same: see where the money goes, to adjust habits, without having to look every day and without setting budgets first.

- **The rules are in one class**, `finances.money.SpendingSignals`, on plain values. *Today* shows what they say and the messages send it, so a page and
  a message cannot disagree, and nothing is lost without a notification channel.
- **The week.** Everyday spending (no bills) of seven whole days against the average of up to twelve weeks before; below four weeks of history there is
  no usual week and no message. The days end the day *before* the message is due, so they are whole and a message made up later says the same. Up to a
  tenth off is "as usual". The category furthest above its usual week is named when it is at least 10.00 above, also in a week that is lower as a whole.
- **It is sent at the day and time of the weekly to-do digest**, by the same scheduler, as a kind of its own with its own switch. One setting for the
  day keeps Settings as it was; two messages because one asks for work and the other does not.
- **Well above usual** (a category in the running month): half more than usual by the same day, at least 30.00 more, and at least a fifth of a whole usual
  month more, so that one early shop run does not count; three payments this month and three earlier months with spending, so that one large
  payment or a new category does not count either. The numbers are a choice, not a measurement: they are constants, to change when the message comes too often or too late.
- **Once per category and month, and not for a category with a budget**: "close to its limit" and "passed its limit" cover those. *Today* marks every
  category that runs high, with a budget or without, and lists it even when it is not among the largest.
- **A new repeating payment** is an open proposal of the fixed costs page. Several are one message. The subject is the highest id told, and only a proposal
  with a higher id is new (`NotificationService.highestSent`): ids only go up, so rejecting or adding one never sends the others again. No table is added.
- **What a cost adds up to in a year** stands beside each running fixed cost and each proposal, except when it is charged once a year: the amount says it then.
- **What leaves** (hard rule 7). By default the kind of event and the owner's own label of the category. With *include amounts and names* also
  amounts and the shop, but the shop only when none of its payments has a bank account number: a transfer can go to a person, and a person's name never
  leaves. A card payment has no such number. So a shop paid by transfer or direct debit stays unnamed, on purpose.
  This is the most the data allows: a transfer that a bank delivers without the number of the other side still has its name. The switch is off by default.
- **Data that does not reach the end** (hard rule 9). A week is complete only when no account that is paid from is stale and each was delivered after its
  last day; the ordinary stale mark allows days or weeks, in which a week without data would read as a good one. When it is not complete, no amount leaves
  and "less" or "as usual" is not said, in the message or on *Today*: what is missing can only add spending, so only "more" is sure.
- **Data that starts late.** The usual week and the usual month count from the first payment of the account that starts last, of those that are paid
  from: a card that was connected a month ago would otherwise run high against a year without it. So *Well above usual* can differ from the plain difference
  when accounts start at different times.
- **A proposal that disappears and comes back** (a charge that is weeks late) is a new one with a new id, so it is told again. That is rare, and the owner
  has not decided on it yet.

**Not chosen.** One message with the to-do digest: it could not be switched off alone. A message per day or per purchase: too many, and a habit is
not one purchase. A stored list of told proposals: the sent events already say it.
