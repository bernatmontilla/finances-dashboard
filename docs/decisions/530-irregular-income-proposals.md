# 530: irregular income proposals

Issue #530, closing the M8 line "An irregular income is proposed with an expected amount". Builds on
[167-income-proposals.md](167-income-proposals.md).

## Decisions

- **Repeating wins.** Detection asks `RepeatingCharges` first (unchanged). Only a payer with no run goes to `IrregularIncome`
  (`finances.accounts`, package-private, pure). There is still one proposal per payer (`group_key`).
- **The rule.** Payments in at least 3 distinct booking months of the 12 calendar months that end with today's month, and one in this
  month or the two before (otherwise it has stopped). Payments outside the window are ignored.
- **The expected amount is the median of the monthly totals**, not the newest payment (as #167 does for a repeating one): an irregular payer
  varies by definition. Payments of one month are added in `long` cents; an even count takes the lower middle value, so no averaging and no
  rounding (hard rule 8).
- **Hiding is unchanged**: `blocked()` runs with the median. An income source of either kind with this payer hides it; a rejection hides it
  while the median stays within `ReservationService.amountClose` of the rejected amount.
- **Confirming** fills the add form with kind irregular and, new, an *expected this month* field (the median) with a hidden
  `expectedMonth`. `IncomeService.create(..., expectedMonth, expected)` writes the source and its `income_expected` row in one
  transaction. Only this month is written: future months would be guessing for the owner. A repeating source with an expected amount is
  refused (`EXPECTED_IRREGULAR_ONLY`).
- **Migration V59** drops and recreates the two derived tables (`income_proposal`, `income_proposal_charge`) with `kind`, and with `rhythm`
  and `first_due` nullable (a check ties them to the kind). SQLite cannot loosen a `not null` in place; the tables hold no owner data and
  fill again at the next detection (the start-up runs it, #527). `income_rejection` is not touched. `kind` has the default `repeating`, so
  an insert written for V46 still works.
- **An existing assertion changed**: `IncomeProposalServiceTest.anAmountBeyondATenthOfTheNewestEndsTheRun` expected no proposal at all for
  four months of payments whose amounts differ beyond the tolerance. Now there is no *repeating* proposal, and the same payer is an
  irregular one at 100.00. The spec changes this behaviour.

## Left out

Expected amounts for later months (#676); leaving categorised or split rows out of detection (#677); splitting one payer into a repeating
and an irregular part (#678). The data export (#528) gets `kind` as a last column of `income_proposals.csv` when it lands.
