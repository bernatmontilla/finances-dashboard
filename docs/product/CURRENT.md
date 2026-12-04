# What is there (before planning round 5)

Facts only, checked against the code at the start of round 5 (2026-12-04, `main` at c84ef6a). No proposals: those go in
`PRODUCT.md` and `ROADMAP.md`. Solidity: **tested** = unit and page tests, **accepted** = the owner
tried it on a running installation, **untried** = tested but not yet tried by the owner.

## What a user can do

| Area | Behaviour | Solidity |
|---|---|---|
| Overview | Two headline numbers (*Private free to spend*, *Business available*) with their age, each opening a build-up with a chart | accepted (card layout untried) |
| Overview | *Needs you* card: inbox count, transfer proposals, fixed-cost flags, consents ending (with Renew), stale accounts, forecast warning, a failing notification channel; "Nothing needs you" when empty | tested, untried |
| Overview | *Still to come this month* card: fixed costs and reservations per scope, with their age | tested, untried |
| Overview | *Budgets* card: budgets near or over, with a bar in the category colour and what the spending rests on | tested, untried |
| Overview | *Wealth* card: net worth today with its age and stale mark, runway line | tested, untried |
| Overview | Accounts with balances; *Sync now* | accepted (card layout untried) |
| Accounts | Link a bank through Enable Banking (consent, attach, unlink); daily sync at 04:30 and on demand | accepted |
| Accounts | Renew an ended consent; figures going stale when a consent expires | untried |
| Accounts | Manual accounts with hand-entered balances; archive and un-archive | untried |
| Accounts | CSV import with column mapping, preview and refused rows | untried |
| Accounts | Accounts list grouped by scope and kind, archived ones folded; account page with the balance first, chart, cards (bank, investment, debt, goals), folded balance history and transactions | tested, untried |
| Transactions | Search and filter (text, account, scope, dates, direction, amount, category) with sums, paging and CSV export; a table on a laptop, a grid per row on a phone, category dot beside the name | tested, untried |
| Transactions | Transaction page: counterparty, amount, date and status first; raw bank text and other details folded; a note per transaction | tested, untried |
| Categories | Categories (create, rename, archive, merge, delete); local rules on counterparty, description or IBAN, ordered; apply rules to existing rows with a preview; rules re-run when an account's scope changes | tested, untried (#358, #359 open) |
| Categories | Review inbox of uncategorised rows booked from an *inbox start date* (default: first day of last month, set on the categories page); correcting offers a rule; categorise one counterparty at once; leave uncategorised | tested, untried |
| Categories | A suggested category per inbox row (newest categorised row of the same counterparty, two-year window), one tap to accept; *Accept all suggestions* on a page with a confirm page | tested, untried |
| Categories | History clean-up (`/history-cleanup`): rows before the start date grouped by counterparty, biggest first; set a category or leave a group uncategorised; progress count | tested, untried |
| Categories | Split a transaction over categories | tested, untried |
| Transfers | Transfers between own accounts proposed, paired, rejected, paired by hand; a list of own IBANs | tested, untried |
| Reservations | Create, edit, set the reserved amount, close against a payment, reopen; yearly repeat; total per scope and a progress bar | untried |
| Fixed costs | Proposed from repeating charges, confirmed, edited, paused, ended; ticked, matched, skipped; price-change and missing flags; one state word per row in a table | partly accepted |
| Fixed costs | A category per fixed cost (offered from the matched transaction, saved only by hand); a booked charge that was never matched counts the month as paid; earlier links dropped when counterparty, account or scope change; matching right after a restore or undo | tested, untried (#375, #378 open) |
| Private expenses | Read from the bookkeeping tool, counted as private spending and income from the business; transfers to own IBANs left out | tested, never run against a real source |
| Income | Income sources (repeating, irregular with an expected amount per month); expected against received with a bar; link incoming rows to a source | tested, untried |
| Budgets | A monthly limit per private category: spent, committed fixed costs still to come (a second bar segment; not a fixed cost that is a transfer between own accounts), left, one state word, month mark | tested, untried |
| Reviews | Monthly review (income, spending per category as bars in category colours, budgets, savings rate, biggest changes, still to do, incomplete-data notice); yearly review with month columns and a category table | tested, untried |
| Forecast | Private balance to the end of the month and three months ahead as a chart with the lowest point marked; a budget's fixed costs taken out of its spread | tested, untried (#453 open) |
| Wealth | Wealth page (`/wealth`): net worth today and over time, parts per kind and scope, every counted account | tested, untried |
| Wealth | Investments: value, amount put in, gain or loss on the account page; total gain or loss over all investment accounts on the wealth page | tested, untried |
| Wealth | Debts: terms, rate changes, pauses, student-loan kind, interest per year, payoff date on the account page; interest this year and debt-free month on the wealth page | tested, untried |
| Wealth | Savings goals (`/goals`), several per account, open ones also on the wealth page; under-water mark red, past-date mark amber; runway (`/runway`) and its line on the wealth page | tested, untried |
| Notifications | Channel through ntfy: Settings shows whether it is configured, last sent with its age, failures, the last ten sent; *Send a test* | tested against a fake ntfy, untried |
| Notifications | After the daily sync: consent ending, a source failed two days running, budget passed, free to spend low (own threshold), forecast low, fixed-cost price change or missing, goal under water; once per event, each kind switchable | tested, untried |
| Notifications | No amount or name unless *include amounts and names* is on; never an amount whose figure is stale; a message that looks like it holds an IBAN is refused | tested, untried |
| Notifications | Weekly to-do digest (#322): one message a week with what waits for you | tested, untried |
| Settings | Theme: system, light or dark | tested, untried |
| Settings | Test the after-tax and private-expenses sources; backup download, restore with confirm and undo; export of all data as a CSV zip (35 files); backup from the command line | partly untried |

## How it looks today

- 45 pages, all rendered on the server. Charts are server-drawn SVG (line charts for balances, net worth, after-tax and the
  forecast; bars for budgets, income, reservations and reviews), each with a folded *Details* table of its values.
- One local script, `app.js` (116 lines): the value under the pointer or focus on line charts and yearly bars. It fetches nothing;
  `Content-Security-Policy: script-src 'self'`; without it every value is in the tables. No inline script (guard test).
- Layout: a fixed menu on the left from 64rem; below that a bar at the bottom (Home, Inbox with its count, Transactions, Plan,
  More) and the menu as a full-screen sheet. Pages use the full width; forms stay at most 40rem. Overview and review cards: one
  column on a phone, two from 64rem, three from 90rem. Lists of transactions, fixed costs and yearly categories are tables on a
  laptop and a grid per row on a phone.
- Menu groups: Home · Inbox · Transactions · Plan (Budgets, Reservations, Fixed costs, Income, Forecast) · Reports (Monthly
  review, Yearly review) · Wealth (Net worth, Accounts, Savings goals, Runway) · Settings.
- Settings is a hub: categories, rules, history clean-up, transfer proposals, own IBANs, theme, bank, after-tax source,
  private-expenses source, notifications, backup. Reachable only from inside another page: build-ups, import, the bank pages,
  the accept-all confirm page and every form.
- Colours: 22 colour tokens (14 meanings: background, surface, text, muted, lines, accent, in, over, attention, planned; 8
  category colours by category id), plus spacing steps and a radius. Light and dark, from the system or the theme switch; a guard
  test checks WCAG contrast. System font. Ages are small badges ("today", "3 d", "2 w"), stale is a red badge with the word.
- 1,813 texts in `messages.properties`.
- Not yet in the new style: Settings and every form (#316), the review inbox (#398, #390), the account page's transaction
  list (#396), the net worth, savings goals and runway pages (#452), the overview's reservation and fixed-cost blocks and the
  close page (#429).

## Data kept

SQLite in the data folder (`finances.db`, migrations V1 to V36): installation, accounts and balances,
transactions with clean fields and notes, CSV mappings, bank consents and sync runs, after-tax values
and fetches, private-expenses fetches, reservations, fixed costs (now with a category) with their payments, proposals and
rejections, categories, rules, hand choices, inbox skips and "no category" marks, transfers, own
IBANs, splits, income sources and expected amounts, budgets, investment flows, savings goals, debts
and their terms. New since round 4: the theme (`appearance`), the inbox start date (`review_inbox_start`), notification
settings (include switch, free-to-spend threshold) and switches, sent notifications, the newest 20 send attempts, and open
warning episodes (`notification_episodes`, `notification_goal_episodes`). Sent records, attempts and episodes are not in the
export. Also in the data folder: the previous database (one undo of a restore), a lock file, a `tmp/` folder and `secrets/`
(Enable Banking key and sessions, source tokens, `ntfy-token`; never backed up).

## What it talks to

Enable Banking (read-only), the after-tax source, the private-expenses source, and an ntfy topic when
`finances.outbound.ntfy.url` is set (optional token, optional click link; Settings warns when names and amounts are on and the host is not private). Nothing
else; the local script makes no requests. `deploy/update.sh` (outside the app) asks GitHub for the newest release each night.

## Half built or missing

- Every M3, M4, M5 and M6 acceptance box in `ROADMAP.md` is still open.
- In progress in plan #323, not on `main`: settings pages and forms in the new style
  (#316), spacing steps (#347), money advanced for someone else (#156, no Advances page yet; #432), accessibility pass (#317).
  #401 (CI review matcher, PR open) changes CI only.
- Notifications are checked only after the daily sync, not after *Sync now* or at start-up (#413, #460); no business-scope
  warnings (#439); fixed-cost and goal messages carry no names (#459). No ntfy server tried yet.
- Categorising: suggestions need a tap; rules are still the only automatic way.
- Investment values from CSV (#280), investment and debt flows from transactions (#279, #287).
- Known possible correctness issues, open: #453 (forecast subtracts a fixed cost that moves money between two counted
  accounts), #358, #359 (categories and rules after an account's scope change), #375, #378 (fixed-cost links after a rhythm
  change; matching at start-up after a command-line restore).
- About 180 open polish and follow-up issues outside any plan.
