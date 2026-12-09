# 518: link a repayment larger than what it pays back

Part of the M8 bundle #641 (follow-up of #156). Decision of planning round 6: the rest of the repayment counts as it would without the link (income).

## What was decided

- **The linked amounts may add up to less than the incoming amount**, never to more (`SUM_OVER`, with the difference). `SUM_SHORT` is gone. Every
  amount is still at most what is open of its advance, and an advance may be linked in part.
- **What is linked is neither income nor a refund; the rest counts as the row would without the link.** One shared piece of SQL says what is linked:
  `TransactionService.SETTLED_CENTS`. `IncomeService.INCOMING_ROWS` keeps a row while its amount is larger than that, and `month` reads
  `amount - SETTLED_CENTS` (so the rest is in the income figures, attributed by IBAN or name like any other row). `SpendingService` leaves a row out
  only when it is wholly linked and counts `amount - SETTLED_CENTS` otherwise, so a categorised repayment is a refund of its category for the rest
  only. A row linked in full behaves exactly as before.
- **`AdvanceService.leftOverCents`** is the one place that works out the rest for the page; the transaction page shows *Left over: €X* with its
  consequence when there is one, and the form's intro says so.
- **Left as it was**: the review inbox still leaves any row with a link out (the owner dealt with it as a repayment); the owner cannot link such a row
  *by hand* to an income source on the Income page (`IncomeException.REPAYMENT`: unlink from the advance first), automatic attribution still gives its
  rest to a source by IBAN or name; a row with links still cannot be split.
- **Existing assertions that changed, because the spec changes the behaviour (hard rule 3)**: the service test that required the sum to be exact now
  states that more is refused and less is linked; the page test no longer expects "less than this money" to be refused and the form says "can be at
  most" instead of "add up to ... exactly".
- **Export**: `advance_settlements.csv` is unchanged in shape; its contract text says the amounts of a transaction add up to at most its amount.

## Left out

Nothing.
