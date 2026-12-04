# 154: the list of splits that need review

Left out of #99, which shows the mark only on list rows and the transaction page. Now there is a page that lists them all, and a notice on the overview.

- **The rule is the one of #99**, not a second one: a split needs review when `transaction_split.amount_cents <> transactions.amount_cents`. `CategoryService.splitsNeedingReview()` and
  `splitReviewCount()` read it with one `select` each (nothing is stored, nothing logged, no amount in a message); `Assignment.splitNeedsReview` and `Split.needsReview()`
  stay as they are. No migration, no dependency.
- **The page `/splits/review`** (`SplitReviewController`, `split-review.html`, a read-only GET; the menu marks Transactions). One row per split, newest booking first: the
  counterparty as a link to the transaction's split section (`/transactions/N#split`, where saving it again takes the new amount and clears the mark), the amount now,
  the date, the account and the sentence *Made for X, now Y* with a sign (never colour alone). Nothing on the page changes a split. Empty: one sentence.
- **Hard rule 9**: the amounts are what the bank delivered, so under the list the delivery age of each account that has a row (`delivered` fragment, the same lines as
  the transactions page). With no row there is no age line, because there is no figure.
- **The overview**: a *Needs you* item `#split-review` ("N splits need checking", a link to the page) when the count is above zero; the empty-card condition is now one
  `th:with` variable (`needsNothing`), so the next item changes one place. The count is a count of rows and carries no age, like the review inbox's.
- **Reachability**: the page is reached from the overview item and from the *check split* mark's transaction page; the menu has no entry for it, because it is a list of
  what needs a look, not a place of its own (like the review inbox's rule offer).
- Tests: `CategoryServiceTest` (the rule, order, saving again, removing), `TransactionsPagesTest` (page, overview item, empty states).
- **Known gap:** the age lines come from the accounts in use, like the transactions page's; a split on an archived account is listed without its delivery age.
