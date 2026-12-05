# 125: debt terms, interest, payoff date and a student-loan kind

First slice of #125 (plan #129, M5). Left out on purpose and filed apart: linking payments to transactions (#287), the monthly payment as
a fixed cost linked from the debt page (#288), the debt figures on the wealth page (#289, needs #265). Mortgages, what-if extra
repayments and notifications are not part of #125.

## What is stored: `debt` and `debt_terms`

Migration `V29__debt_terms.sql` adds two tables (new tables only; not the `account` table, so `accounts.csv` and every existing row stay
as they are). `debt` has one row per debt account that has a kind: `general` or `student`. `debt_terms` is the history: yearly interest
rate, monthly payment and the plain date the terms apply from, one row per change, at most one per day (unique index). `DebtService` is
the only writer. No sync, import, restore or migration writes either table (hard rule 10); the backup is the whole database file, so they
are in it without a format change, and an older backup (database version 27) restores with both empty (`BackupServiceTest`). Nothing is
logged (hard rule 11). Both are in the CSV data export as `debts.csv` and `debt_terms.csv`, at the end of the zip (additive, contract
updated; the old assertion that `investment_flows.csv` is the last file was changed for that).

The rate is stored as **thousandths of a percent** (`2.565%` is `2565`), an integer between 0 and 100 000 (hard rule 8). The owner types
it as a percentage with at most three decimals, `.` or `,` as the separator, with a parser of its own (`DebtService.parseRate`):
`Money.parse` would call `2,565` ambiguous. No sign, no fourth decimal, nothing above 100, nothing empty. The payment is typed like any
amount and is not negative.

The kind decides one thing: a **pause** (a payment of 0) is allowed only on a student loan. A general loan refuses a payment of 0
(`PAUSE_NOT_GENERAL`), and a kind cannot change to general while a pause is entered (`KIND_HAS_PAUSE`). No lender-specific rule is built
in: both kinds are calculated the same way. A pause is just a terms row with payment 0. "Interest still accrues during a pause, unless the
terms say otherwise" means the owner enters rate 0 on that row. The first terms of a debt choose its kind (the form asks for it only
then); it can be changed on the account page afterwards. Terms are taken for an account of kind `debt` of any source, not the bookkeeping
account and not while archived; a change of the account's kind away from debt is refused while it has a kind of debt or terms (`KIND_CHANGE_HAS_TERMS`; a kind stays when its terms are removed, so the export never lists a debt for an account that is not one; the
same idea as `KIND_CHANGE_HAS_PUT_IN`). A date in the future is accepted (a rate the lender announced) and shapes the projection from its day.
Terms of another account are a 404.

The monthly payment is stored in `monthly_amount_cents` (and `monthly_amount` in the export), not `payment_cents`: the guard test
`GuardTest.noCodeCanStartAPaymentOrAskForAPaymentScope` (hard rule 6) refuses every string in the main code that contains "payment", and a
read-only app that calls a column "payment" would only teach the guard to look away. The interface and the messages still say "monthly
payment" (the word of PRODUCT.md); only strings in Java and SQL avoid it.

## The rule: one step per month, one rounding rule

`finances.money.DebtSchedule` (pure, `long` only). A step falls on the **last day of each month**. In a step the interest of the month is
added to the balance and then the payment is taken off. The terms of a step are the row with the newest `applies_from` on or before the
day of the step, so terms dated 15 March apply to the step of 31 March, and a month whose last day is before the first terms has no step.
A balance dated D already includes every step dated on or before D: the steps after it start with the first month-end after D (so a
balance dated on a month-end has had that month's step).

**The rounding rule** (the only one): `interest = (balance_cents * rate_thousandths + 600 000) / 1 200 000`, integer division. That is the
yearly rate divided by twelve, rounded **half up** to the cent: for 6.000% a month is 0.5% of the balance, and 4 849.625 cents is 4 850.
`Math.multiplyExact` and `addExact` are used: a result that does not fit a `long` is reported ("too large to work out"), never wrapped.
The last payment is the smaller of the payment and what is owed, so the balance ends at exactly 0.

## The lender wins

Every balance the owner enters (one per day, `AccountService.dailyHistory`) starts the calculation again. The remaining balance shown is
the newest entered balance, with its age and the stale mark of its account: without linked payments (#287) a calculated "today" balance
would assume payments that may not have happened. When at least one step falls between the previous balance and the newest one, the page
shows the newest balance minus the balance the calculation expected on that day, with its sign ("differs from the calculation by +100.75"),
or says it matches. The difference is shown, not hidden.

## What the page shows (and how each figure is dated)

- **Interest this year and last year**: the sum of the interest of the steps dated in that year and on or before today, each step
  calculated from the balance before it, restarting at each entered balance. These are **calculated** figures, not read from payments; the
  page says so. When the first counted step of a year is not January (no balance or no terms before it), the line names the month it counts
  from. A year without a step shows "no figure", never 0.
- **Projected payoff**: from the newest balance, month by month. It ends with a date (the month of the step that brings the balance to 0), or
  without one and with a reason: nothing owed ("paid off"), the payment does not cover the interest (the last terms pay more than 0 but not
  more than the interest), paused with no end entered (the last terms pay 0), not paid off within 35 years from today, an amount too large.
  With no terms or no balance the page says what to enter and shows no figure.
- **Interest still to pay**: the interest of the projected steps dated after today.
- Every figure of the calculation names "the balance of <date>" it starts from and carries the `stale` fragment when that balance is stale
  (hard rule 9; the debt limit is 100 days by default). The terms are the owner's own record and never go stale.
- The remaining balance line says "Owes …": the existing test that an amount owed is never shown as available money stays as it was.

## The hand calculations (the tests use these numbers)

Worked out apart from the code with integer arithmetic (rate in thousandths, `(b*r + 600000) // 1200000`).

**General loan**: 10 000.00 owed on 2026-01-31, 6.000% (6000), payment 200.00.

| Month-end | Interest | Payment | Owed after |
|---|---|---|---|
| 2026-02-28 | 50.00 | 200.00 | 9 850.00 |
| 2026-03-31 | 49.25 | 200.00 | 9 699.25 |
| 2026-04-30 | 48.50 (4 849.625 cents, half up) | 200.00 | 9 547.75 |

It goes on for 58 steps. The last, 2030-11-30, has interest 0.68 and a payment of 136.16 (less than 200.00) and leaves 0.00. Total
interest 1 536.16. With today in February 2026 all of it is still to pay: 1 536.16.

**Student loan**: 6 000.00 owed on 2025-12-31. Terms: from 2025-01-01 2.400% and 100.00 (0.2% a month); from 2027-01-01 3.600% and 100.00
(0.3% a month; the yearly rate change); from 2027-04-01 3.600% and 0.00 (a pause of April, May and June); from 2027-07-01 3.600% and 100.00.
Today 2027-07-15.

- 2026: twelve steps, interest 13 229 cents (132.29): 12.00, 11.82, 11.65, 11.47, 11.29, 11.12, 10.94, 10.76, 10.58, 10.40, 10.22, 10.04.
  The balance after December is 4 932.29.
- 2027: January 14.80, February 14.54, March 14.28 (balance after March 4 675.91); the pause adds 14.03, 14.07 and 14.11 and pays nothing
  (4 689.94, 4 704.01, 4 718.12). Interest in 2027 up to today: 85.83.
- Payoff: 69 steps in all, the last on 2031-09-30 with a payment of 94.96. Interest still to pay (steps after 2027-07-15): 376.84.
- With rate 0 in the terms row of the pause the three months add no interest and the balance stays 4 675.91; interest in 2027 up to
  today 43.62 (14.80 + 14.54 + 14.28); still to pay 369.87; the payoff month is the same, 2031-09.

## Why not

- A rate as a decimal, or a percentage in tenths: a lender's rate has three decimals (`2.565`); thousandths keep it an integer.
- A separate "pause" flag: a payment of 0 is the pause, and whether interest counts is the rate of that row. One thing to enter, not two.
- A column on `account` for the kind: a new table keeps `accounts.csv` and the `account` table unchanged (hard rule 4), as V27 did.
- A calculated balance for "today": it would assume payments that may not have happened (#287 adds them).
