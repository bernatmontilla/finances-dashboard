# 560: undo a dismissed debt suggestion

Left out of #287. "Not this debt" stored a row in `debt_link_rejection` and the transaction was never suggested for that debt again,
with no way back. Fixed costs, income and transfers already have an undo for a rejection; the debt page now has one too.

## What the owner sees

On a debt account's page, under the suggestions, a folded **Dismissed suggestions (N)** list (date, amount, account) with *Ask again* on
each row. *Ask again* deletes that one dismissal; the row is suggested again at the next page read when it still fits the rule of #287
(counterparty, amount, window). It is not linked by this: confirming stays a second step.

## Decisions

- `DebtService.dismissed(accountId)` lists the dismissals of this debt whose row is still booked spending (as `links` does); a dismissal of
  a row that was corrected to money in is kept but not listed. `DebtService.askAgain(accountId, transactionId)` deletes the one row.
- A transaction that was not dismissed for this debt (also one dismissed for another debt) is `NOT_FOUND`, so the route answers 404, like
  *Remove* of a link. Asking again twice: the second call is a 404, nothing is stored.
- Same `requireEditable` as every other write: an archived account refuses.
- Route `POST /accounts/{id}/debt-links/{transactionId}/ask-again`; no Java or SQL string says "payment" (`GuardTest`).
- No migration, no export change: `debt_link_rejections.csv` already lists what is stored, and a deletion leaves fewer rows.
- Nothing is logged (hard rule 11).
