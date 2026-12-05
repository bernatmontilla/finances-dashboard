# 167: Proposing income sources from incoming transactions

Slice 2 of #118. After each sync and import the app looks for booked incoming private money that repeats, such as a monthly subsidy,
and lists it as a proposal on the income page. A proposal changes no figure until the owner adds it through the add form of #118; a
rejection is the owner's data and only its undo deletes it (hard rule 10). It is the same design as `71-fixed-cost-proposals.md`.

## The rule: `RepeatingCharges`, unchanged

`RepeatingCharges.find` takes positive cents, so income received is passed as it is (`amount_cents > 0`) where fixed-cost spending is
passed negated. Only its documentation was widened; there is no second detector and no second set of thresholds:

- *`FixedCostService.MATCH_DAYS` (7 days, both ends included).* Income attribution (`IncomeAttribution.monthMeant`) also accepts a
  booking within `MATCH_DAYS` of an expected date. A row the detection accepts as "about a month after the last" is therefore a row
  that the confirmed source puts in its own month. One constant for "about the date".
- *`ReservationService.amountClose` against the newest amount.* The same tolerance as for fixed costs: a tenth of the newest amount, in
  integer cents.
- *The newest amount, not the median.* The confirmed source is created with the newest amount as its expected amount, so the newest
  payment is exactly as expected and the next one is compared with it. A median could make a just-confirmed source look off on the
  payment it rests on.
- Three payments for a rhythm of up to a quarter, two for half-yearly and yearly, and a group that stopped (the newest payment plus one
  rhythm plus 7 days is already past) is not proposed.

## What is read and how a payer is told

- Rows: booked, `amount_cents > 0`, not a transfer, on a private account that is not the bookkeeping one, archived accounts included.
  This is the filter of `IncomeService.INCOMING_ROWS`, so "is this row income" is answered the same way. Rows that have an
  `income_choice` are left out: the owner already said what they are, including "no income of any source".
- The last 25 months (`FixedCostProposalService.LOOK_BACK_MONTHS`), streamed in date order, never loaded as one list.
- *The group is the payer on the delivered fields*: the IBAN when the row has one, else the normalised delivered name. The `clean_*`
  columns are not used. Fixed costs group on clean values (#112) because their matching reads them; income attribution matches the
  delivered fields (`118-income-sources.md`), so the group must be the one the confirmed source will match.
- A row with neither an IBAN nor a name has no payer and is skipped. There is no scope: income is private only.

## What hides a proposal

Checked in `detect()` and again when the proposals are read, so creating a source hides its proposal at once:

- an income source that has this payer, decided as `IncomeAttribution.payerOf` decides it: the IBAN when the source has one, else the
  normalised name. A source without a payer, including the built-in "Paid by the business", blocks nothing;
- a rejection of the same payer (its IBAN, else its name key) at an amount within `amountClose` of the proposal's. A raise beyond the
  tolerance is proposed again; no range is stored.

## Storage and writers

V41 only adds `income_proposal`, `income_proposal_charge` and `income_rejection`. `IncomeProposalService` is the only writer of the
three. `detect()` reads outside any write transaction and replaces the proposals in one short one that begins with a no-op update, so
the single SQLite writer is taken at once; ids are kept by `group_key`. It writes no table of the owner. It runs after the fixed-cost
detection in the sync and the import, each in its own try that logs only the exception class.

Removing a source brings its proposal back at the next detection, not at once: a proposal that a source hid is not stored, so there is
nothing to show until the next sync or import (or an undo of a rejection, which detects at once).

## Left out (own issues)

Detection after a restore (#527; an undo of a rejection already detects at once), the data export zip (#528), the overview's "needs me" line (#529) and an irregular source
with an expected amount (#530). `storedProposals()` and `storedCharges()` of the spec are not written: nothing reads them until the
export (#528) exists.
