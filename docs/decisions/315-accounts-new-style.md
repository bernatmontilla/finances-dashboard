# 315: the accounts list and the account page in the new style

The Accounts list (`/accounts`) and the account page (`/accounts/{id}`) follow *Look and use*: number first, details on tap. No figure,
route, form field, stored row, migration, dependency or script file changes. First slice of #315; the Net worth, Savings goals and Runway
pages are #452.

- **List**: one `<section>` per scope (`h2`, `Scope` order), inside it one `<h3>` per kind (`Kind` order, a kind without an account left
  out), each with its own `ul.list.rows`. The rows are unchanged (name, balance with age badge and stale mark, kind word, delivered). The new
  `AccountViews.kindGroups` does the grouping; `groups` stays for the overview. No icon: the heading and the kind word in the row say the kind.
- **Archived accounts**: one closed `<details id="archived-accounts">` whose summary carries the count (`accounts.archived.count`), with the
  same rows and their *Restore* form. The old key `accounts.archived` is no longer used by a template and is kept (keys are never removed here).
- **Account page order**: name and meta line, notices, `#account-balance` (the newest balance, large, through the `balance` fragment so it has
  the age badge, the bank type note, "Owes …" for a debt and the stale mark), the chart, the actions, the `.cards` grid (`#account-bank`,
  `#account-investment`, `#account-debt`, `#account-goals`; the grid is left out when there is no card), *Enter a balance*
  (`<details id="balance-new">`, open when `error` is set), `#balance-history` and the transactions.
- **`latest`** is `AccountViews.balance(newest entry, today, latest bank balance, zone)`, the rule of the list row, so the page and the list
  never show two ages for one balance.
- **Folds in the cards**: the bank card never folds the consent-ended warning or *Renew*. In the investment card the value, put in, gain and
  percent stay visible and the deposits and withdrawals are folded (open when `flowError` is set). In the debt card the kind and the computed
  lines stay visible and the terms, the hint, the list and both forms are folded (open when `termsError` is set). `id="terms"` moved from the
  `h3` to the `<summary>` (browsers open the closed `<details>` around a fragment target; nothing in the code links to `#terms` today). The goals card is `goalBlock`, unchanged.
- **Balance history** is a `<table class="balance-history">` (date, balance, a visually hidden actions column with *Correct* for a manual
  account that is not archived) inside `<details id="balance-history">`, the same markup as the `fold` fragment but with an id. Shortening the
  list for long daily histories stays in #267.
- **Assertions changed (hard rule 3)**: none. New tests cover the grouping, the archived fold, the order of key figure and chart, the stale mark,
  the owed figure, the open-on-error folds and the cards.
- **Left to later**: the transactions of the account page as a table (#396), the other three Wealth pages (#452).
