# Product

One page. What this is and is not. Written in a planning round (skill `plan-product`), changed
only in one. `intake` reads it before writing any spec, so what is written here decides what gets
built without asking.

## Purpose
A self-hosted personal finances dashboard. It brings bank accounts, savings, investments and
debts together in one place and shows what is really free to spend: money set aside for taxes or
for upcoming expenses is not counted as spendable. Each installation holds one person's data and
runs on that person's own machine; the repository contains code only.

## Users and usage
A single user per installation, on a private network.
- **Phone, at a glance**: the overview with the headline numbers and what is still to come.
- **Laptop, periodic review**: categorising, the monthly review, and maintaining reservations,
  budgets, fixed costs, investments and debts. On a laptop the app uses the whole screen.
- **Notifications** tell the owner when something needs them, so they do not have to look every day.

## Look and use
The app does a lot; it should look simple. These hold for every page. How they look (colours, type,
parts, page patterns) is in [DESIGN.md](DESIGN.md), with pictures in `design/`.
- **Number first, details on tap.** A page leads with its one to three key figures or a chart.
  Explanations, assumptions and build-up lines fold away behind *Details*; nothing is removed, only
  folded. Help is a sentence under the thing it explains, not a *?* to open.
- **One thing to do at a time.** A page or card has at most one filled button: the thing most likely
  wanted next. What needs a decision comes first, as a question with its two or three answers; the
  rest of a row's actions are on that row's own page. No row shows more than three actions.
- **Said once, in plain words.** A figure's age is quiet text next to it (*yesterday*, *5 days ago*).
  When it is stale the figure carries a small ⚠ (read aloud as *out of date*), and the cause and the
  way to fix it are said once, on *Today* and on the page of the source. Dates read *22 Dec*, never `2026-12-22`.
  A sentence a first-time reader cannot follow is a bug.
- **Layout.** On a phone, one column and a bottom bar (Today, To do, Transactions, Plan, More). From
  about 1024 px wide, a bar at the top and the page centred below it at a comfortable width: *Today*
  as a grid of cards, long lists (transactions, accounts, reviews) as tables, forms at a reading width.
- **Menu.** Today · To do (with its count) · Transactions · Plan (Budgets, Fixed costs, Reserved,
  Income, Advances, Forecast) · Wealth (Net worth, Accounts, Savings goals, Runway) · Reports
  (Monthly review, Yearly review) · Settings (Categories and rules, Bank and sources, Transfers and
  own IBANs, Notifications, Backup and export, Appearance). A group's pages are tabs at the top of
  each of its pages. Budgets, Reserved, Advances, Savings goals and Runway are in the menu once they
  are used, or always when switched on in Settings. No page is reachable only from inside another
  page, forms and detail pages excepted.
- **Colour with one meaning.** A calm neutral background with cards and one accent (indigo) for
  actions and the current menu item. Green is money in or on track, red is over or below zero,
  amber needs attention or is out of date, slate is reserved or planned. Eight category colours are
  used the same way in every chart; a ninth category and on repeats a colour in another shape. Colour never carries meaning alone: there is always a word or a
  sign. Light and dark follow the system, with a switch in Settings.
- **Accessible, and checked.** WCAG 2.2 AA: contrast in light and dark, every control reachable and
  visible by keyboard, labels on every field, tap targets of at least 44 px, landmarks and headings
  a screen reader can follow, text that can grow to 200% and a page that reflows at 320 px, no
  motion for someone who asked for none. Each page is walked by keyboard and read by its headings
  before its change merges; what can be checked by reading files is a guard test.
- **Script is an extra.** One script file served by the app itself may add conveniences (values on
  hover in a chart, keyboard shortcuts in *To do*); every page works without it.

## Features

### Overview
- Two headline numbers, shown side by side: **Private free to spend** and **Business available**.
  Each opens a build-up that shows how it is calculated and how it went over time.
- Folded below them, **Yours in total**: the two numbers added, shown only when both are, with the
  age of the older one and stale when either is. It replaces neither number and is used for nothing
  else (not the forecast, runway, budgets or a notification).
- **Fixed costs still to come this month**, per scope, shown next to the headline numbers and not
  subtracted from them.
- Every figure carries its age. A figure whose source failed, expired or is too old is marked
  stale.

### Accounts and transactions
- Bank accounts linked through Enable Banking (read-only), with balances and transactions synced
  daily and on demand.
- Manual accounts with a balance that is updated by hand, and transactions imported from CSV.
- Each account has a scope (private or business) and a kind (current, savings, investment, debt).
- Transfers between own accounts are recognised and count as neither income nor spending. Money the
  business pays to the owner (a reimbursement, a salary) is not a transfer: it is income on the
  private account (see *Income sources*).
- Search and filter across all transactions; a free-text note per transaction.
- Export of all data to CSV. Backup to a single file, and restore from it. The app makes one by itself every week, keeps the
  newest few in a folder the owner chooses, and says so when it could not.

### After-tax business amount
- The amount available after estimated taxes is read from an external bookkeeping source through
  a small fixed contract ([docs/contracts/after-tax-source.md](../contracts/after-tax-source.md)).
- This amount replaces the gross balance of the business accounts in *Business available*.
- The dashboard performs no tax calculation. Without a configured source, the business number is
  not shown.

### Private expenses paid from a business account
- Private expenses that were paid from a business account (for example with the company card) are
  read from the bookkeeping tool through a second small contract
  ([docs/contracts/private-expenses-source.md](../contracts/private-expenses-source.md)).
- They count as private spending: in categories, budgets and the reviews; and, because the business
  paid them, as income from the business, so the savings rate is not hurt by them. One paid to one of
  the owner's own IBANs is money moved between own accounts and counts as neither (it counts where it
  arrives). They do not change any headline number, *Private free to spend* included; *Business
  available* already reflects them.
  They are stored on an account of their own that holds no balance.
- Money moved from a private account back to the business account (for example repaying a
  company-card purchase) lowers the income from the business; it is not spending.
- Like every figure from a source they show their age and go stale (see the contract).
- The source is optional and read-only; without it nothing about it is shown, except as a step of the
  first setup list when a business account or the after-tax source is in use.

### Categorisation
- Transactions are categorised automatically by local rules on counterparty, description or IBAN.
  Each transaction shows which rule matched.
- Correcting a category offers to save the correction as a rule for that counterparty.
- A review inbox lists the transactions without a category from the **inbox start date** on
  (default: the first day of the previous month, changeable in Settings). Older rows without a
  category are not asked about; the reviews show them as *not categorised*.
- A row in the inbox comes with a **suggestion**: the category the same counterparty got most
  recently, accepted in one tap. For a payee without history it is what the shop looks like: the shop type the
  bank sent, else the brand, else a word in the name or the text. The row says so. Suggestions are local and
  store nothing by themselves.
- **Familiar payees are filed automatically**: once the owner has chosen the same category for a payee twice
  in a row (or once, three times or never, as set in Settings), its later payments get that category without asking. They are marked *filed automatically*, *To
  do* lists the newest, and one tap corrects one; after a correction the app asks about that payee again
  until two choices agree. Only money out, and only what the inbox would ask about. A rule comes first, and
  a choice by hand always wins.
- A **history clean-up** view groups older rows without a category by counterparty, biggest first,
  so a few choices categorise most of the history. Using it is optional.
- A transaction can be split over several categories.
- Part of a payment can be marked as advanced for someone else, with tracking of whether it was
  paid back; the advanced part does not count as own spending. An advance that will not come back
  can be written off: its open rest then counts as own spending.

### Reservations and fixed costs
- A reservation is a virtual pot for an upcoming expense: name, amount, due date, scope,
  optionally repeating yearly. It shows the amount to set aside per month, reduces the headline
  number of its scope, and is closed against the real payment. No money is moved.
- Fixed costs are proposed from repeating transactions and count only after being confirmed; they
  can be edited, rejected or added by hand. Totals are shown per month and per scope.
- A fixed cost that changes price or does not arrive is flagged.
- Business fixed costs can be read from the bookkeeping tool through a third small contract
  ([docs/contracts/business-fixed-costs-source.md](../contracts/business-fixed-costs-source.md)).
  They are shown, with their age, among the business fixed costs and in *Still to come*, and never
  subtracted again: the after-tax amount from the same tool already counts them. The source is
  optional and read-only.

### Income, budgets, review and forecast
- Income comes from several **income sources**, each with its own rhythm: a repeating one (a
  monthly subsidy or allowance) is proposed from incoming transactions and counts after being
  confirmed; an irregular one (pay for some months, a transfer from the business) is entered as the
  amount expected in a given month. The review shows expected against what arrived.
- An optional monthly budget per private category, with progress during the month. What is left is
  not carried over.
- Everyday spending this month so far, apart from the bills, per category and compared with the usual
  by the same day, on *Today*; a category leads to its counterparties and their payments.
- The months of a category and of a counterparty side by side with the usual month, the counterparties
  of all categories with the largest first, and how often something was bought there and for how much.
- A monthly and a yearly review: spending per category compared with the average, the biggest
  changes with the counterparties behind them, income and the savings rate.
- A forecast of private balances to the end of the month and the next three months, from income
  sources, fixed costs, reservations and the average spending of categories without a budget,
  showing the lowest expected balance.

### Savings, investments and debt
- Savings, investments and debts as balances over time, and net worth.
- The business counts in net worth as the owner chooses: with *Business available* instead of the balances of
  its current and savings accounts (the default, for a business that is the same in law as its owner), with
  the full balances of its accounts, or not at all (for example a separate company). Never two of these at once. Without an
  after-tax source the first choice counts the full balances.
- Investments are one value per account, updated by hand or by CSV, together with the amount put
  in, so the gain or loss shows without share prices.
- A debt has an interest rate and a monthly payment, and shows interest per year, remaining
  balance and payoff date. Two kinds: a general loan with a fixed monthly payment, and a student
  loan whose monthly amount is set by the lender, whose rate can change each year, and whose
  payments can pause.
- Savings goals with a target amount and date on a savings or investment account. Several goals on
  one account are filled from its balance one after the other, or hold a fixed share of it. Each has
  its progress, the monthly amount needed, and the month it is reached at the pace so far.
- Runway: the number of months savings cover average spending, per scope.

### Notifications
- Pushed through **ntfy**: one HTTP POST to a topic URL the owner configures (a self-hosted ntfy on
  the private network, or a public server). Settings makes one with a random name, says how to connect a phone, and has a test button.
- A message says what happened and links to the page. By default it names only the kind of event
  and the owner's own labels for a category, budget or savings goal; it carries **no amount,
  counterparty, fixed-cost or account name** ("A fixed cost changed price", "Budget
  Going out passed its limit"). One switch, *include amounts and names* (meant for a self-hosted
  server), adds amounts, fixed-cost and account names and counterparties. A person's name and an IBAN are
  never sent. The owner's own labels are sent as typed, so Settings says next to the switch that a
  label should hold no amount or name; Settings also warns when the switch is on and the ntfy host
  is not on the private network.
- The link needs the address the dashboard is reached at on the private network; without it a
  message has no link. That address is visible to the ntfy server.
- Sent once per event, never repeated every day:
  - data problems: a bank consent ends within 7 days; the bank sync, the after-tax source, the
    private-expenses source or the business-fixed-costs source failed two days in a row; an automatic backup could not be made;
  - money warnings: a budget is near its limit (the overview's *near* rule) or was passed; *Private free to spend* goes below zero or below a
    threshold the owner sets; the forecast low point goes below the threshold the overview's
    forecast warning already uses (zero unless configured); *Business available* goes below zero or
    below a threshold the owner sets;
  - spending without a budget: a category runs well above its usual this month, at most once a month per category;
    how everyday spending of the last seven days compares with a usual week, once a week, with the category furthest above its usual;
  - fixed costs and goals: a fixed cost changed price or did not arrive; repeating spending was found
    that may be a new one; a savings goal fell behind;
  - a weekly digest: how many rows wait in the inbox and how many proposals wait.
- Each kind can be switched off.

### AI assistant
- The owner can let an AI assistant of their own, such as Claude, use the dashboard: off by default, switched on in *Settings, AI assistant*, as
  *read only* or *read and edit*, with a key that is shown once (`docs/decisions/ai-assistant.md`).
- It reads the figures the pages show, with their age, and the transactions. Account numbers are masked.
- With *read and edit* it sets categories, adds rules and categories, renames categories, writes notes and sets budgets. Each change is listed in Settings
  and can be put back there; what the owner changed since then stays, and so does an added category that is in use.
- It never moves money, deletes transactions or accounts, or touches bank links and settings.

## What must always hold
1. **Read-only.** The app never moves money and never starts a payment.
2. **Nothing leaves the machine** except requests to Enable Banking, the configured after-tax,
   private-expenses and business-fixed-costs sources and the configured notification channel. No telemetry, no external fonts, scripts or
   images. A notification carries no amount, counterparty, fixed-cost or account name
   unless the owner turned on *include amounts and names*; a person's name and an IBAN never.
   What an AI assistant reads leaves the machine too, only after the owner switched that access on and connected it (*AI assistant*).
3. **Amounts are integer cents with a currency**, never floating point.
4. **No figure without its age.** A value whose source failed, expired or is older than its limit
   is shown as stale, never as if it were current.
5. **Manually entered data is never lost** by a sync, an import or an upgrade: corrections,
   rules, notes, splits, reservations, fixed costs, budgets, goals, debts, manual balances. Reading
   the same data twice imports nothing twice. Backup and restore are one file.
6. **Secrets and real data live only in the data folder** of the installation: never in the
   repository, in logs or in error messages.

## What it will not do
- No payments or transfers.
- No multiple users and no login system: the app binds to localhost and relies on the private
  network in front of it for access control. Only the connection of an AI assistant has a key of its own.
- No bookkeeping, invoices or tax calculation.
- No live stock prices and no per-share positions.
- No second currency and no conversion: an installation has one currency, the euro unless another one is chosen before the first amount is stored. An
  account in another currency is refused.
- No cloud AI in the app and no third-party analytics; categorising is local rules and local suggestions only. The owner can connect an AI
  assistant of their own choice (*AI assistant*); the app itself never calls one.
  The history is not categorised for the owner: older rows may stay *not categorised*.
- No native mobile app; it is a web page that works well on a phone.
- No receipt scanning and no document storage.
- No interface language per device or per person: an installation has one, English, Dutch or Spanish (`docs/decisions/languages.md`). The documentation is in English.
- No Docker image for now; it ships as one jar.

## Words
- **Account**: one place money sits or is owed. Has a *scope* and a *kind*.
- **Scope**: `private` or `business`. Every account, reservation and fixed cost has one.
- **Kind**: `current`, `savings`, `investment` or `debt`.
- **Source**: where an account's data comes from: `bank` (Enable Banking), `csv` or `manual`.
  Private expenses paid from a business account come from the `bookkeeping` source.
- **Consent**: the time-limited approval given at a bank for Enable Banking to read an account.
- **After-tax available**: the amount the external bookkeeping source reports as available after
  estimated taxes.
- **Private free to spend**: balances of private current accounts minus open private reservations.
- **Business available**: after-tax available minus open business reservations.
- **Yours in total**: *Private free to spend* plus *Business available*, shown folded below them.
- **Reservation**: a virtual pot for an upcoming expense. No money moves. The page that lists them
  is *Reserved* in the menu.
- **Fixed cost**: a confirmed repeating expense with an amount and a rhythm.
- **Income source**: where income comes from: repeating (confirmed from transactions) or irregular
  (an amount expected in a given month).
- **Private expense**: a private payment made from a business account, as the bookkeeping tool
  reports it.
- **Transfer**: a pair of transactions between two own accounts.
- **Own IBANs**: the IBANs of the accounts in the dashboard plus any the owner added to a list of own
  IBANs. A private expense paid to one of them is *money between own accounts*: not a *Transfer*
  (it has no pair on the business side), and counted as neither spending nor income.
- **Rule**: a local match on counterparty, description or IBAN that sets a category.
- **To do**: the page that collects everything that needs the owner: the review inbox, possible
  transfers, fixed costs that need a decision and possible income sources.
- **Review inbox** (*Categorise* on the *To do* page): the transactions without a category from the
  inbox start date on.
- **Today**: the first page (the overview): everyday spending this month, the headline numbers, what
  needs the owner and what is still to come.
- **Bills**: the payments of the fixed costs, and the ones a reservation was closed against.
  **Everyday spending** is all other spending: what a habit can change.
- **Usual**: the average of the twelve months before (or as many as there are). For the month that
  is still running, each of them counts up to the same day of the month.
- **Setup list**: the few steps before the dashboard sees all spending (link the banks, own IBANs,
  older categories, fixed costs, private purchases on the business card), on *Today* until they are
  done or the owner hides it.
- **Inbox start date**: the first booking date the inbox asks about.
- **Suggestion**: the category the inbox proposes for a row, from the same counterparty's most
  recent category, or for a new payee from the *kind of shop* it looks like. A suggestion alone sets nothing.
- **Kind of shop**: supermarket, restaurant, petrol station and so on, as the bank or the name of a shop says it.
- **Filed automatically**: given a category without asking, because the owner's last two choices for that payee
  were the same.
- **Advance**: part of a payment made for someone else, owed back to the owner.
- **Notification**: a short message pushed through ntfy when something needs the owner.
- **Stale**: older than allowed, or from a source that last failed.
- **Holding**: a savings, investment or debt account seen as a balance over time.
- **Runway**: months of average spending covered by savings.
- **Data folder**: the one folder outside the repository that holds the database and the secrets.
- **Assistant**: an AI program outside the app that the owner connected to it with a key.
