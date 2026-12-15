# 773: the demo's consent need is a card or a link, so its test no longer reads the card text

## Problem
`DemoDataTest` asserted on Today the card sentence "The consent for Example Bank ends on … (in 9 or 10 days)".
Since #724 Today shows at most three need cards and the rest as links under *Also waiting*; the link text
(`today.also.consentEnds`) has no end date. The demo's three more urgent needs (an expired consent, out-of-date
accounts, a forecast below zero; the last one depends on the day of the month) pushed the consent that ends soon
into the list from 2026-12-15 on, and the test failed on those dates.

## Decision
One assertion changed (hard rule 3), following the behaviour #724 specified, not weakening it:
- On `/`: the need `consent-ends-<id>` exists (card or link; the id is on both) and says "in 9 or 10 days".
- The end date is asserted where it is always shown: "Consent valid until <date>" on `/settings/bank/consents/<id>`,
  with the date taken from the stored `valid_until`, converted in the clock's zone as `BankController` does.

The other assertions on `/` in `DemoDataTest` were checked: none depends on a need being one of the first three
(`CONSENT_EXPIRED` and `ACCOUNTS_STALE` rank first and second, queue needs use the same text as card and link).
A clock set early and late in the month is not used: part of the demo data reads the real clock (`Instant.now()` in `DemoBank`), so replacing the
`Clock` bean would move only part of the demo and split it from the app. The card case with its date stays covered by
`StalePagesTest`.

The also-list link text is unchanged; whether it should carry the date is #774.
