# What is there (before planning round 6)

Facts only, checked against the code at the start of round 6 (2026-12-09, `main` at 24ca8fa, plus #229 merged the same day). No proposals: those go in
`PRODUCT.md` and `ROADMAP.md`. Solidity: **tested** = unit and page tests, **accepted** = the owner
tried it on a running installation, **untried** = tested but not yet tried by the owner. Nothing of M7 (plan #478) is accepted yet.

## What a user can do

| Area | Behaviour | Solidity |
|---|---|---|
| Overview | Two headline numbers (*Private free to spend*, *Business available*) with their age, each opening a build-up with a chart | accepted (card layout untried) |
| Overview | *Needs you* card: inbox count, transfer proposals, fixed-cost flags, consents ending (with Renew), stale accounts, forecast warning, a failing notification channel, splits that need checking, a stale after-tax or private-expenses source, an after-tax address change; "Nothing needs you" when empty | tested, untried |
| Overview | *Still to come this month* card: fixed costs (overdue ones with a word and a sign) and reservations per scope with a bar, the business fixed costs of the bookkeeping tool still to come, with their age | tested, untried |
| Overview | *Budgets* card: budgets near or over, with a bar in the category colour and what the spending rests on; the stale mark on "All budgets are on track" itself | tested, untried |
| Overview | *Wealth* card: net worth today with its age and stale mark, runway line | tested, untried |
| Overview | Accounts with balances; *Sync now* (also runs the data-problem, fixed-cost and goal checks and records Business available) | accepted (card layout and checks untried) |
| Accounts | Link a bank through Enable Banking (consent, attach, unlink); daily sync at 04:30 and on demand | accepted |
| Accounts | Renew an ended consent; figures going stale when a consent expires | untried |
| Accounts | Manual accounts with hand-entered balances; archive (now with an archive date) and un-archive | untried |
| Accounts | CSV import with column mapping, preview and refused rows; a balance column now gives one balance per day, never over a day that already has one | untried (per-day balances tested, untried) |
| Accounts | Accounts list grouped by scope and kind, archived ones folded; account page with the balance first, chart, cards (bank, investment, debt, goals), the newest 30 balances with older ones folded, and the transactions as the same table as `/transactions` | tested, untried |
| Accounts | A scope change is refused while hand choices or split parts of the old scope remain; the refusal links each row and offers *Clear these choices* (a confirm page); rules that contradict their account are flagged on the rules page. The account form refuses an IBAN that is on the own-IBANs list | tested, untried |
| Accounts | Rename the private-expenses (bookkeeping) account; nothing else of it can change | tested, untried |
| Transactions | Search and filter (text, several accounts, scope, dates, direction, amount, category, income source) with sums, paging and CSV export; search ignores accents and case and also finds a counterparty IBAN; sort by date, counterparty or amount; with the script the filter applies on change | tested, untried |
| Transactions | A table on a laptop, a grid per row on a phone; marks for *Possible transfer* (a link to the proposals) and *name completed* (a missing or cut-off name filled from other rows of the same IBAN); long notes clipped; delivery age with the time of day | tested, untried |
| Transactions | *Choose several rows*: tick rows of one page and give them one category (hand choices, no rule) | tested, untried |
| Transactions | Transaction page: counterparty, amount, date and status first; raw bank text and other details folded; a note; *Back to the list* keeps the filters | tested, untried |
| Categories | Categories (create, rename, archive, merge, delete); local rules on counterparty, description, IBAN and, with one of those, the bookkeeping tool's category hint; apply rules with a preview (it also refreshes rule results hidden under a hand choice or split); usage, set-by and the delete guard count only rule results that show | tested, untried |
| Categories | Review inbox from an *inbox start date* (default: first day of last month); correcting offers a rule; *No category* in the row; per counterparty with its count: categorise or leave the ticked rows uncategorised; categorise ticked rows of different counterparties (`/review/several`); keyboard shortcuts with the script (Enter, 1 to 9, s, ?) | tested, untried |
| Categories | A suggested category per inbox row, one tap to accept; *Accept all suggestions* with a confirm page | tested, untried |
| Categories | History clean-up (`/history-cleanup`): rows before the start date grouped by counterparty; one category for several groups at once, or tick rows inside a group; *Undo* right after a write | tested, untried |
| Categories | Split a transaction over categories, with a part marked *no category* or advanced for a person; `/splits/review` lists splits whose amount changed since | tested, untried |
| Advances | Plan, Advances (`/advances`): *Owed to you* with its age, open advances oldest first, repaid ones folded; money paid back is linked from the incoming transaction's page and is neither income nor a refund | tested, untried |
| Transfers | Transfers between own accounts proposed, paired, rejected, paired by hand; a move to an own account that has no IBAN in the dashboard is proposed when the counterparty name is that account's name (#229); a row of a recognised pair can be paired with another row in one step; a list of own IBANs whose name and scope can be edited | tested, untried |
| Reservations | Create, edit, set the reserved amount, close against a payment (a private expense included), reopen; yearly repeat; total per scope and a progress bar | untried |
| Reservations | A proposed payment on the reservations page (one tap to close); the close page searches and pages beyond its 60-day window and keeps its boxes after a refusal; change or remove the payment of a closed reservation | tested, untried |
| Fixed costs | Proposed from repeating charges, confirmed, edited, paused, ended; ticked, matched, skipped; price-change and missing flags; one state word per row in a table, sortable by name, amount per year or date | partly accepted (sorting untried) |
| Fixed costs | A category per fixed cost; *Propose a category* for every uncategorised one on one page; *Make a rule from this*; matching after a restore or undo, at start-up and in the daily run; earlier links dropped after a change of counterparty, account, scope, rhythm or first charge | tested, untried |
| Fixed costs | Choose the matched payment by hand; mark next month as paid early; *Past months* per fixed cost (twelve months, one word each) | tested, untried |
| Fixed costs | Proposal rows: each charge links to its transaction, the counterparty IBAN, the proposed account; a charge can be left out (*Not part of it*, undo); a confirmed proposal starts at its oldest charge | tested, untried |
| Fixed costs | Business fixed costs read from the bookkeeping tool: shown in the business group, per month and year, still to come and overdue, with their age; never subtracted from *Business available*; *Test* in Settings | tested against a fake source, never run against a real one |
| Private expenses | Read from the bookkeeping tool, counted as private spending and income from the business; transfers to own IBANs left out | tested, never run against a real source |
| Income | Income sources (repeating, irregular with an expected amount per month); expected against received with a bar; link incoming rows, also categorised ones, to a source; pause and resume a repeating source | tested, untried |
| Income | Repeating incoming money proposed as an income source (add or reject); the built-in *Paid by the business* can be renamed and keeps that name when it is made again | tested, untried |
| Budgets | A monthly limit per private category: spent, committed fixed costs still to come (how much is overdue and how much due later), left, one state word, month mark; a limit can be planned for a later month (up to 24 ahead) and taken back | tested, untried |
| Reviews | Monthly review (income with its lists folded, spending per category as bars with values on hover, budgets, savings goals as they stand now, fixed costs and reservations of the month, savings rate, biggest changes, still to do, incomplete-data notice); yearly review with month columns and a category table | tested, untried |
| Forecast | Private balance to the end of the month and three months ahead as a chart with the lowest point marked; the lowest *Private free to spend* and its figure per period; the average spending of categories without a budget; what each budget leaves after its fixed costs; a fixed cost between two counted accounts left out | tested, untried |
| Business | Business build-up: *Business available* over time from a daily record (from the first recorded day; earlier days are not guessed); gross balance and what was held back over time | tested, untried |
| Business | After-tax address changed: the old values are set apart and named on Settings, the build-up and *Needs you*; *Same source, keep the history* or *Remove the old history* (a confirm page) | tested, untried |
| Wealth | Wealth page (`/wealth`): net worth today and over time (an archived account counts until its archive date), parts per kind and scope, every account in use; the business counts with Business available, with its balances or not at all (Settings) | tested, untried |
| Wealth | Investments: value, amount put in, gain or loss on the account page; on the wealth page the total and per scope, put in since the newest values, a chart of value and put in | tested, untried |
| Wealth | Debts: terms, rate changes, pauses, student-loan kind, interest per year, payoff date; a lender, suggested payments to confirm or reject, linked payments and a balance calculated for today; the monthly payment as a linked fixed cost. Wealth page: interest this year and still to pay, debt-free month | tested, untried |
| Wealth | Savings goals (`/goals`), several per account; runway (`/runway`) with a history chart, runway with investments, and a business runway | tested, untried |
| Notifications | Channel through ntfy: Settings shows whether it is configured, last sent with its age, failures, the last ten sent; *Send a test* | tested against a fake ntfy, untried |
| Notifications | After the daily sync: consent ending, a source failed two days running, budget near or passed, free to spend low, *Business available* low (own threshold), forecast low, fixed-cost price change or missing, goal under water or past its date; once per event, each kind switchable. The data-problem, fixed-cost and goal checks also run after *Sync now* | tested, untried |
| Notifications | No amount or name unless *include amounts and names* is on (then also the counterparty or account name of fixed-cost and goal messages); never an amount whose figure is stale; a message that looks like it holds an IBAN is refused | tested, untried |
| Notifications | Weekly to-do digest: one message a week naming only what waits; a failed send is retried within the same week | tested, untried |
| Settings | Theme: system, light or dark; forecast warning threshold | tested, untried |
| Settings | Test the after-tax, private-expenses and business-fixed-costs sources; backup download, restore with confirm and undo; export of all data as a CSV zip (46 files, read from one snapshot); backup from the command line | partly untried |

## How it looks today

- 58 pages, all rendered on the server. Charts are server-drawn SVG (line charts for balances, net worth, investments, debts,
  after-tax, gross and held back, Business available, runway history and the forecast; bars for budgets, income, reservations
  and reviews), each with a folded *Details* table of its values (one row per month before the last year).
- One local script, `app.js` (284 lines): the value and a cursor line under the pointer or focus on line charts, the yearly bars,
  the inbox shortcuts and the transactions filter on change. It fetches nothing. `Content-Security-Policy: default-src 'self';
  script-src 'self'; style-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'`; a guard test keeps templates
  and the script within it. Without the script every value is in the tables and every form has its buttons.
- Layout: a fixed menu on the left from 64rem; below that a bar at the bottom (Home, Inbox with its count, Transactions, Plan,
  More) and the menu as a full-screen sheet. Pages use the full width; forms stay at most 40rem. Overview, review and wealth
  cards: one column on a phone, two from 64rem, three from 90rem. Lists of transactions (also on the account page), fixed costs,
  advances and yearly categories are tables on a laptop and a grid per row on a phone. Every page has one header, nav, main and
  footer in that order (guard tests for labels, headings and landmarks).
- Menu groups: Home · Inbox · Transactions · Plan (Budgets, Reservations, Fixed costs, Income, Advances, Forecast) · Reports
  (Monthly review, Yearly review) · Wealth (Net worth, Accounts, Savings goals, Runway) · Settings, expanded in the menu
  (Categories and rules, Inbox start date, History clean-up, Transfers and own IBANs, Bank links, Sources, Notifications, Backup
  and export).
- Settings is a hub: categories, rules, inbox start date, history clean-up, transfer proposals, own IBANs, theme, bank, after-tax,
  private-expenses and business-fixed-costs sources, forecast warning, notifications, backup. Every Settings page and section
  starts with one line on what it is for; refusals show beside the field too. Reachable only from inside another page:
  build-ups, import, the bank pages, the split review, confirm pages (accept all, clear choices, remove old history,
  fixed-cost categories), the choose-a-payment pages and every form.
- Colours: 22 colour tokens (14 meanings, 8 category colours by category id), plus spacing steps (a guard test refuses a literal
  step value) and a radius. Light and dark, from the system or the theme switch; a guard test checks WCAG contrast. System font.
  Ages are small badges ("today", "3 d", "2 w"), stale is a red badge with the word.
- 2,337 texts in `messages.properties`.
- Not yet in the new style: the form style on the forms outside Settings (#474), the review inbox, build-up and import lists
  (#475, #398).

## Data kept

SQLite in the data folder (`finances.db`, migrations V1 to V57; V20, V44, V51 and V52 are not used): installation, accounts
(with an archive date) and balances, transactions with clean fields, a folded search text and notes, CSV mappings, bank consents
and sync runs, after-tax values (with a source fingerprint, never shown or exported) and fetches, private-expenses fetches,
reservations, fixed costs with their payments, hand-chosen matches, proposals, left-out charges and rejections, categories, rules
(with an optional category hint), hand choices, inbox skips and "no category" marks, transfers, own IBANs, splits with their
category, "no category" and advanced parts, settlements of advances, income sources, expected amounts, pauses, proposals and
rejections, the chosen name of *Paid by the business*, budgets (also for later months), investment flows, savings goals, debts,
their terms, lenders, payment links and rejections and linked fixed costs, the theme, the inbox start date, notification
settings (include switch, three thresholds, digest day and time) and switches. Also derived: sent notifications, the newest 20
send attempts, open warning episodes, the business fixed costs of the tool with their fetches, and one *Business available*
record per day; these, and income proposals and rejections, are not in the export. Also in the data folder: the previous
database (one undo of a restore), a lock file, a `tmp/` folder and `secrets/` (Enable Banking key and sessions, source tokens
including `business-fixed-costs-token`, `ntfy-token`; never backed up).

## What it talks to

Enable Banking (read-only), the after-tax source, the private-expenses source, the business-fixed-costs source
(`finances.outbound.business-fixed-costs.url`, optional token), and an ntfy topic when `finances.outbound.ntfy.url` is set
(optional token, optional click link; Settings warns when names and amounts are on and the host is not private). Nothing else;
the local script makes no requests. `deploy/update.sh` (outside the app) asks GitHub for the newest release each night.

## Half built or missing

- Every M3 to M7 acceptance box in `ROADMAP.md` is still open; plans #323 and #478 have all rows done.
- Investment values from a
  CSV (#280) and investment flows from transactions (#279) were left out of M7. The demo keeps no folder and has no fixed
  scenario (#189, in M8).
- Business fixed costs: not in the export, no notification when the source fails, not matched against own fixed costs, not in
  forecast, budgets or runway. *Business available* history: no reserved line (#598), not exported (#599), no Private free to
  spend history (#601). An address change is handled for the after-tax source only (#626), not for a port change (#624).
- Debts: the balance calculated for today is not yet used by net worth, the chart or the payoff (#558, #559). Advances cannot be
  written off (#517). The export holds one database connection while the zip downloads (#523).
- Notifications: no ntfy server and no real bookkeeping endpoint tried yet. Categorising: suggestions and shortcuts need a
  keystroke or tap; rules are still the only automatic way.
- 88 open issues in all, most of them polish and follow-ups outside any plan.
