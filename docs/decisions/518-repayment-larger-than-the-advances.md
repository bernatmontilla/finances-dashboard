# 518: link a repayment larger than what it pays back

Part of bundle #641 (M8). Follow-up of #156. The owner's choice in planning round 6 (`docs/decisions/plan-round-6.md`): the rest of the repayment counts as
it would without the link (income).

## What was decided

- **The linked amounts may be less than the incoming amount, never more** (`SUM_OVER` stays; `SUM_SHORT` is gone). The incoming row still has to be
  booked, private, not a transfer, without a split, without a link on the Income page and not from an own IBAN.
- **What is left counts as it would without the link.** One SQL piece, `TransactionService.PAID_BACK_CENTS`, says how much of a row the settlements take.
  - Income (`IncomeService.INCOMING_ROWS`): a row stays in the income figures while it is larger than what is linked, and `month` reads its amount as
    `amount - linked` (`RECEIVED_CENTS`), so a payer of an income source or "other income" gets only the rest. A row whose links take all of it is out, as before.
  - Spending (`SpendingService`, the plain-row branch): the row counts for `amount - linked` (a refund in its category when it has one, and the rows left out
    as income carry that size); a row taken wholly counts nothing. The two split branches no longer carry the old repayment clause: a row with a split cannot be a
    repayment, and a repayment cannot be split.
  - Review inbox (`REVIEW_INBOX_WHERE`): a row linked for a part stays in the inbox like any other incoming row; one linked for all of it leaves.
- **The transaction page says it**: when some of the money is not linked, a line shows how much, from `AdvanceService.restOf` (a view subtracts nothing). The
  form's text and the Advances page's intro say that more money than advances is fine.
- **Nothing stored changes**: no migration, the settlements keep their meaning (amount linked), the CSV needs no new column (only the sentence about their sum).

## Left as it is

- The hand link to an income source (Income page) is still refused for a row that has a settlement, and a row with such a link still cannot be linked to
  an advance: the two exclude each other, as before. With a partial repayment the owner might want both; this is not done here.

## Existing assertions changed (hard rule 3, the spec changes the behaviour)

- `AdvanceServiceTest.theAmountsMustAddUpToTheIncomingAmountExactly` became `theAmountsMayBeLessThanTheIncomingAmountButNeverMore`: less than the incoming
  amount is now saved (it was `SUM_SHORT`); more is still `SUM_OVER` with the same difference.
- `AdvancesPagesTest`: the form text "add up to €30.00 exactly" is "can be at most €30.00", and the test of a refused sum now covers only "more"; "less" is
  saved and the rest shows as income.
