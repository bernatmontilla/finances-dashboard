# What is there (before planning round 4)

Facts only, checked against the code at the start of round 4 (2026-12-01). No proposals: those go in
`PRODUCT.md` and `ROADMAP.md`. Solidity: **tested** = unit and page tests, **accepted** = the owner
tried it on a running installation, **untried** = tested but not yet tried by the owner.

## What a user can do

| Area | Behaviour | Solidity |
|---|---|---|
| Overview | Two headline numbers (*Private free to spend*, *Business available*) with their age, each opening a build-up with a chart | accepted |
| Overview | Attention lines: stale figures, consent ending soon, fixed-cost flags, inbox count, transfer proposals, budgets near or over, forecast low point, runway | tested, untried |
| Overview | Accounts with balances; *Sync now* | accepted |
| Overview | Fixed costs still to come and reserved, per scope | untried |
| Accounts | Link a bank through Enable Banking (consent, attach, unlink); daily sync at 04:30 and on demand | accepted |
| Accounts | Renew an ended consent; figures going stale when a consent expires | untried |
| Accounts | Manual accounts with hand-entered balances; archive and un-archive | untried |
| Accounts | CSV import with column mapping, preview and refused rows | untried |
| Accounts | Account page: balance history chart, transactions, investment section, debt section, goals | tested, untried |
| Transactions | Search and filter (text, account, scope, dates, direction, amount, category) with sums, paging and CSV export of the list | tested, untried |
| Transactions | Clean counterparty and description, raw bank text reachable; a note per transaction | tested, untried |
| Categories | Categories (create, rename, archive, merge, delete); local rules on counterparty, description or IBAN, ordered; apply rules to existing rows with a preview | tested, untried |
| Categories | Review inbox of rows without a category; correcting offers a rule; categorise all rows of one counterparty at once; leave uncategorised | tested, untried |
| Categories | Split a transaction over categories | tested, untried |
| Transfers | Transfers between own accounts proposed, paired, rejected, paired by hand; a list of own IBANs | tested, untried |
| Reservations | Create, edit, set the reserved amount, close against a payment, reopen; yearly repeat | untried |
| Fixed costs | Proposed from repeating charges, confirmed, edited, paused, ended; ticked, matched, skipped; price-change and missing flags | partly accepted |
| Private expenses | Read from the bookkeeping tool, counted as private spending and income from the business; transfers to own IBANs left out | tested, never run against a real source |
| Income | Income sources (repeating, irregular with an expected amount per month); expected against received; link incoming rows to a source | tested, untried |
| Budgets | A monthly limit per private category with spent, left and on track | tested, untried |
| Reviews | Monthly review (income, spending per category, budgets, savings rate, biggest changes, incomplete-data notice); yearly review with bars | tested, untried |
| Forecast | Private balance to the end of the month and three months ahead, lowest point, assumptions | tested, untried |
| Wealth | Investments: value, amount put in, gain or loss, on the account page | tested, untried |
| Wealth | Debts: terms, rate changes, pauses, student-loan kind, interest per year, payoff date, on the account page | tested, untried |
| Wealth | Savings goals (`/goals`), several per account; runway (`/runway`) | tested, untried |
| Settings | Test the after-tax and private-expenses sources; backup download, restore with confirm and undo; export of all data as a CSV zip; backup from the command line | partly untried |

## How it looks today

- 42 pages, all rendered on the server, no JavaScript. Charts are server-drawn SVG.
- One column, at most `44rem` (about 700 px) wide on every screen, laptop included.
- The navigation is 13 plain links in one wrapping row (a grid of three at phone width): Overview,
  Accounts, Transactions, Categories, Budgets, Monthly review, Yearly review, Savings goals,
  Reservations, Fixed costs, Income, Forecast, Settings.
- Reachable only from inside another page: the review inbox, rules, transfer proposals, own IBANs,
  runway, build-ups, import, the bank pages and every form.
- Colours: 11 variables (background, text, muted, line, blue accent, red danger, green incoming,
  orange owed, surface), light and dark from the system setting; system font. 1,484 texts in
  `messages.properties`.
- Rules from the design pass (#78, #108, #109): one layout fragment per page, rows of label and
  amount, long text clipped, ages folded into a short phrase.

## Data kept

SQLite in the data folder (`finances.db`, migrations V1 to V30): installation, accounts and balances,
transactions with clean fields and notes, CSV mappings, bank consents and sync runs, after-tax values
and fetches, private-expenses fetches, reservations, fixed costs with their payments, proposals and
rejections, categories, rules, hand choices, inbox skips and "no category" marks, transfers, own
IBANs, splits, income sources and expected amounts, budgets, investment flows, savings goals, debts
and their terms. Also in the data folder: the previous database (one undo of a restore), a lock
file, a `tmp/` folder and `secrets/` (Enable Banking key and sessions, source tokens; never backed up).

## What it talks to

Enable Banking (read-only), the after-tax source, the private-expenses source. Nothing else: there
is no notification channel in the code. `deploy/update.sh` (outside the app) asks GitHub for the
newest release each night.

## Half built or missing

- Every M3, M4 and M5 acceptance box in `ROADMAP.md` is still open.
- No wealth page and no net worth (#265, now in plan #129 with #281, #285, #289, #293).
- Notifications (M6) and money advanced for someone else (#156): only in `PRODUCT.md`.
- Categorising: the review inbox holds every uncategorised transaction ever synced or imported,
  however old. Rules are the only automatic way.
- Investment values from CSV (#280), investment and debt flows from transactions (#279, #287).
- Known possible correctness issues, open: #273, #271, #269 (categories), #178, #184, #274 (fixed
  costs), #208 (forecast double-counting a budget and a fixed cost).
- About 120 open polish and follow-up issues outside any plan.
