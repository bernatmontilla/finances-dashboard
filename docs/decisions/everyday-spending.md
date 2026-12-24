# Everyday spending apart from bills, month by month, and per shop

The owner's first question is where the money goes, to adjust habits. After *This month's spending on Today* (`spending-this-month.md`) the
owner chose six ideas from comparable apps; there is no issue for them. This file is about the first part: everyday spending, the months of a
category and a shop, and how often something is bought.

- **Bills are apart on Today.** A rent of 950.00 on top of 400.00 of shopping hides what the shopping does. The card leads with *everyday
  spending* and its own usual; *Bills* and *All spending* are one line each below it. Without a bill in this month or in the usual one the card
  is what it was: *Spent this month*.
- **A bill** is a payment that pays a fixed cost (matched, or only arrived in the window of a charge, #504) or that a reservation was closed
  against. That was already the rule by which the forecast tells events from everyday spending; it is now one class, `finances.sync.Bills`, that
  both use. A payment of a fixed cost the owner has not confirmed counts as everyday spending. In the window of a charge that was not matched, the newest payment
  to that counterparty is taken for it whatever its amount, as in the forecast.
- **The usual has bills too.** A figure whose usual holds bills says so also when none was paid yet this month, so "less than usual" on the page of a category or a
  counterparty is not a riddle.
- **Everyday plus bills is all spending** (`EverydaySpendingTest`). The monthly review, the budgets and the page of a category keep counting both,
  so their figures still add up from the transactions list; the page of a category says how much of it is bills.
- **Month by month** (`MonthlyReview.months`): the month and the twelve before it, as columns with a line at the usual month. These are whole months, and so
  is the usual the line stands for; the figure above the chart is still compared up to the same day, and the text says which is which. The running
  month is said to be not over. Months before the first payment are empty, not zero. The chart is hidden from a screen reader: the sentence under it and
  the table in the fold say the same.
- **Where you spend most** (`/spending/payees`): the counterparties of everyday spending over all categories, the largest first, fifteen and the rest in
  a fold.
- **One counterparty** (`/spending/payee`): over all categories and with its bills. It is named by the id of one of its transactions (`of`), never by its
  name, so no name is in an address or in the log of a proxy. It can only be a counterparty of a private account.
- **How often** (`MonthlyReview.often`): the number of payments and the average of one, against the usual number up to the same day (in tenths,
  whole numbers only) and the usual amount of one. It tells "more often" from "more expensive". The parts of a split payment are one time; a refund is none and does not
  lower what one time costs, though it lowers what was spent.

**Not chosen.** Marking single payments as "everyday" or "bill" by hand: confirming a fixed cost does that already. A shop's name in the address: see above.
