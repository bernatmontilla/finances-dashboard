# 823: every in/out amount of a row reads through AmountText.signed

Issue #823 (left out of #736). Part of M11. Only what a page shows changes: no figure, route, form field, stored value or export
changes.

## What

- `AmountText.signed` is the one place that writes the sign of an amount: `+ €12.50`, `− €43.21` (U+2212 and a space), `€0.00`.
  The rows named in the issue now use it for their `amount`: the inbox, accept, group and several rows, the split form, the parts of a
  split and the no-category parts (`CategoryViews`); the list row, the detail and the transfer candidates (`TransactionViews`);
  the received rows of the income page (`IncomeViews`); the received rows and the left-out rows of the monthly review
  (`MonthlyReviewViews`).
- The record shapes stay (`amount` text plus `boolean incoming`). `incoming` is only the green cue now; the direction is in the
  text. Its other uses (`transfer.from`/`to`, `split.advance.hint`) did not change.
- `TransactionViews.Row` lost `signedAmount`: its `amount` is the signed text, so the cell and the aria-label of the select
  checkbox say the same thing. This replaces the note of #726 that aria labels keep the unsigned `Row.amount`.
- A transfer row in the list keeps its sign and stays uncoloured, as before.

## What stays as `Money.format()`

Figures and sentence arguments, not the in/out amount of a row: totals and sums (the totals of a list, income totals, received
from sources, expected, difference, review totals), `SplitView.madeFor` and `now`, the advance figures, the rule offer, filter
chips, `SplitReviewController.Row`.

`buildup.minus` stays `−{0}`: it is an operator in the build-up sum (a reservation is subtracted), not the direction of a
transaction. It is the one allowed key of the guard.

## Guard

`DesignGuardTest.noTemplateAndNoMessageWritesTheSignOfAnAmount` reads the files: no template puts a `+`, `−` or `-` (and a
space, and a `€`) in front of a Thymeleaf expression inside a `|...|` literal or a quoted literal joined with `+`, and no message
value puts one in front of a `{n}` placeholder, except `buildup.minus`. A seeded test shows both kinds are found and
that `${row.amount}`, a literal `− €43.21` and `'name-' + ${id}` are not.

## Changed expected texts (hard rule 3)

Old form `-€43.21` / `€12.50` (with a green class only) became `− €43.21` / `+ €12.50` on purpose, as the issue says. The page
tests that carried the old text are listed in the PR.

## Left out

Filed as their own issues: the history clean-up, advance payback and transaction payback rows and the rule offer (#830); whether
`buildup.minus` should move too (#831).
