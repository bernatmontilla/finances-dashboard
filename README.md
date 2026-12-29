# finances-dashboard

A self-hosted personal finances dashboard for one person. It brings bank accounts, savings,
investments and debts together in one place and shows what is really free to spend: money set
aside for taxes or for upcoming expenses is not counted as spendable. Each installation holds one
person's data and runs on that person's own machine; this repository contains code only.

## Build and start it locally

You need a JDK 25. The build runs every test and produces `target/finances-dashboard.jar`:

```bash
bash scripts/dev/build.sh
```

Start it on an empty data folder (it is created on first start, together with the SQLite database):

```bash
java -jar target/finances-dashboard.jar --finances.data-dir=/path/to/empty/folder
```

Then open <http://127.0.0.1:8080/>. The application listens on `127.0.0.1` only; publishing it on
a private network is the installer's job.

| Setting | Meaning |
|---|---|
| `finances.data-dir` (or the environment variable `FINANCES_DATA_DIR`) | **Required.** The folder that holds the database. Starting without it, or twice on the same folder, fails with a clear message. |
| `server.port` (or `SERVER_PORT`) | The port, default `8080`. |
| `finances.web.allowed-hosts` (or `FINANCES_WEB_ALLOWED_HOSTS`) | Extra names the dashboard may be opened on, separated by commas, for example `dash.example.com`. Only needed when it says that it does not answer on an address you use yourself; empty by default. See *Publishing the app on a private network* in `docs/install.md`. |
| `finances.import.max-file-size` (or `FINANCES_IMPORT_MAX_FILE_SIZE`) | The largest CSV file that can be uploaded, default `10MB`. |
| `finances.freshness.bank-sync-hours` | A bank account is marked stale when its last successful sync is older than this many hours, default `36`. |
| `finances.freshness.current-days` | A manual or CSV *current* account is marked stale when its newest balance is older than this many days, default `14`. |
| `finances.freshness.savings-days` | The same for a *savings* account, default `45`. |
| `finances.freshness.investment-days` | The same for an *investment* account, default `100`. |
| `finances.freshness.debt-days` | The same for a *debt*, default `100`. |
| `finances.freshness.after-tax-hours` | The after-tax value is marked stale when the moment the source calculated it (`as_of`) is older than this many hours, default `48`. |
| `finances.freshness.private-expenses-hours` | The list of private expenses is marked stale when the moment the source calculated it (`as_of`) is older than this many hours, default `48`. |
| `finances.freshness.business-fixed-costs-hours` | The list of business fixed costs from the bookkeeping tool is marked stale when the moment the source calculated it (`as_of`) is older than this many hours, default `48`. A value below 1 stops the application at start. |
| `finances.budgets.near-percent` | A budget is listed on the overview as *near* when what was spent is at least this whole percent of its limit (and not over it), default `80`. A whole number from 1 to 100; any other value stops the application at start with a message. |
| `finances.forecast.warn-below-euros` | The overview warns when the lowest balance the forecast expects is below zero or below this many whole euros (or whole units of the currency you chose), default `0` (only below zero). A whole number from 0 to 1000000; any other value stops the application at start with a message. |
| `finances.outbound.after-tax.url` (or `FINANCES_OUTBOUND_AFTER_TAX_URL`) | The address of the after-tax source: an `http` or `https` address of a host, without credentials, query or fragment. Empty (the default) means no source. The token is a file in the data folder, see `docs/install.md`. |
| `finances.outbound.private-expenses.url` (or `FINANCES_OUTBOUND_PRIVATE_EXPENSES_URL`) | The address of the private-expenses source: an `http` or `https` address of a host, without credentials, query or fragment (the dashboard adds the `from` query). Empty (the default) means no source. The token is a file in the data folder, see `docs/install.md`. |
| `finances.outbound.business-fixed-costs.url` (or `FINANCES_OUTBOUND_BUSINESS_FIXED_COSTS_URL`) | The address of the business-fixed-costs source: an `http` or `https` address of a host, without credentials, query or fragment (the dashboard sends no query). Empty (the default) means no source. The token is a file in the data folder, see `docs/install.md`. |
| `finances.outbound.ntfy.url` (or `FINANCES_OUTBOUND_NTFY_URL`) | The topic address of the notification channel (ntfy): an `http` or `https` address of a host, without credentials, query or fragment. Empty (the default) means no channel and nothing is sent. The token is a file in the data folder, see `docs/install.md`. |
| `finances.outbound.ntfy.click-base-url` (or `FINANCES_OUTBOUND_NTFY_CLICK_BASE_URL`) | The address the dashboard is reached at on your private network, with the same checks and without a trailing `/`: a notification links to its page there. Empty (the default) means no link. The ntfy server sees this address, see `docs/install.md`. |
| `finances.outbound.ntfy.public-server` (or `FINANCES_OUTBOUND_NTFY_PUBLIC_SERVER`) | The server on which *Settings, Notifications* makes an address for a phone; ntfy's public server by default. Empty hides that button |

The limits for bank, current, savings, investment and debt accounts and the time of the daily update can also be set in the app, under *Settings, Bank and
sources*. What is set there wins; an empty field goes back to the value above.

Every limit is a whole number of 1 or more; a smaller one stops the application at start with a message.

*Today* starts with a short setup list (link the banks, check the categories, confirm the fixed costs) and
shows only the steps that are left until they are done; the whole list stays under *Settings*, *Bank and sources*.

Open *Accounts* to add an account (a name, a scope `private` or `business`, a kind `current`,
`savings`, `investment` or `debt`, and an optional IBAN) and to type in its balance with the date it
is from. Every balance is kept: the account page shows the history, newest first. Amounts can be
typed as `1234,56`, `1.234,56` or `1234.56`; `1,234` is refused because it is not clear what it means.
An account is archived, never deleted.

An account whose source is *CSV import* takes files exported from a bank: on its page, *Import a CSV
file* shows a preview and how the file is read (separator, encoding, header row, date format, decimal
separator, which column is which), all of which can be corrected. The mapping is kept per account for
the next upload. Importing the same file twice adds nothing; rows that cannot be read are listed and the
others are imported. The file is held in memory for the preview only and is not kept. A *balance after*
column adds one balance per day of the file to the balance history; a day that already has a balance (typed or imported) is left alone, except that a day an earlier
file only partly held is completed by a later file that holds it in full. A day you remove from the history stays removed when the same file is imported again. A row that cannot be read leaves out its own day
only, and the report names it. On an investment account fed by CSV files, a file with only a date and a value per row adds those values to the balance history in the same way.

Every balance is shown with its age in words ("today 07:10", "yesterday", "12 days ago"), and a
balance that may be out of date carries a ⚠; tap it (or hover it) for the reason: *sync
failed*, *consent expired*, *no successful sync for 2 days* or *not updated for 20 days*. A bank account
is judged by its sync, a manual or CSV account by the date of its newest balance, with the limits above.
*Today* says each cause once, under the number, with the way to fix it, and announces a bank consent that ends within 14 days with a
*Renew* button before it makes anything stale. Archived accounts are not counted.

### Reservations or fixed costs?

Both are lists kept by hand, and both stay out of each other's way. A **reservation** builds up towards **one**
payment (an insurance bill in December, a new laptop): what is reserved so far is held back from the headline number of its
scope. A **fixed cost** **repeats** (rent, a subscription, a quarterly premium): the *Fixed costs* page gives its monthly and yearly
totals per scope and says which of them are still to come this month, and the overview shows that total beside the headline
numbers, never subtracted from them. For the current month a fixed cost is *paid* once you mark it as paid, or once a matching booked payment arrives (give it the
counterparty's IBAN or name; the amount within 10 % and the date within 7 days), and *still to come* otherwise (unticking a matched
month wins over the match; "still to come" then shows how old the transactions behind it are); a yearly one is simply "next due" in the other months. Use a fixed cost for what comes back, and a reservation for the
one big bill you can see coming, not both for the same expense.

A fixed cost with a counterparty also tells you when something is off, and never changes by itself: a **price change** (the latest charge is
more than 10 % from the stored amount: take over the new price or keep the old one) and a **missing** charge (nothing arrived within 7 days
of its date, after a delivery that should have had it: mark it paid, skip this period or end the fixed cost). The overview shows one line
when any are open (price changes and missing charges, and the proposals below).

After each sync and import the app also looks for fixed costs you did not enter: booked spending to one counterparty that comes back every
month, two months, quarter, half year or year at about the same amount (within 10 %; at least three charges, two for half-yearly and yearly,
and still running). They are listed on the *Fixed costs* page as **proposals**, with when the latest charge was booked. *Add as fixed cost*
opens the add form filled in; *Not a fixed cost* hides the proposal until the price changes by more than 10 %, and the rejection can be
undone on the same page. A proposal changes no number until you add it, and a counterparty that already has a fixed cost is never proposed.

### Income

The *Income* page lists your private **income sources** and shows one calendar month at a time (with links to the months before and after).
A **repeating** source (a subsidy, an allowance) has an amount, a rhythm and a first expected date; an **irregular** source (pay in some
months, a transfer from the business) has no rhythm, and you enter the amount you expect for each month on the page. For each source the
month shows what was expected, what was received and the difference; income linked to no source is listed as *other income*. A booked
incoming payment counts for the source that has its payer (IBAN, else name), for the month it was meant for when it arrives a few days
early or late. Whatever you choose by hand (*Link*, *Not income of this source*) beats the payer, and *Let the dashboard decide* takes your
choice away. Linking a payment to a source that has no payer yet gives it that payer, so the next one counts by itself. Transfers between your
own accounts are never income; a payment from your business account is. Like everything on the dashboard, the figures say how old the
transactions behind them are, and are marked stale when an account is.

### Suggested for a new shop

The first payment to a shop comes with a suggested category too, when the app can tell what kind of shop it is: from the
shop type your bank sends, else from the brand or a word in its name. *To do* says why, for example *This looks like a
supermarket*. Nothing is stored until you accept it. The app looks nothing up on the internet for this. The brands come from the public
[name-suggestion-index](https://github.com/osmlab/name-suggestion-index) (BSD-3-Clause).

### Filed automatically

Once you have chosen the same category for a payee twice, in two separate answers, its later payments get that category without asking and
no longer wait in *To do*. They are marked *filed automatically*; *To do* lists the newest ones, and the *Category* filter of the transactions
page lists them all. One tap on another category corrects a payment, and the app then asks about that payee again until two of your choices in a
row agree. Money coming in is never filed this way, and a rule you made always comes first.
*Settings, Categories and rules* changes the two into one or three choices, or switches it off.

### Budgets

To start without working out amounts, open *Start from what you usually spend* on the *Budgets* page: it lists the private categories with an
average month over the last twelve months at most, a limit for each (as usual, or 10% or 20% less) and saves the ticked ones in one go. Categories that
are mostly bills are left out. The page of a category (from *Today* or the monthly review) shows its budget, or a link to set one.

The *Budgets* page gives a private category (or one for both scopes) an optional **monthly limit**, and shows one calendar month at a
time. For the current month each budget shows what was spent so far, the limit, what is left and whether spending is *on track* for the day
of the month; past months show what was spent against the limit that applied then, and what is left over is never carried into the next
month. A limit set or changed on the page applies from the current month on: earlier months keep the limit they had, and removing a budget
ends it from this month on. Only booked money on your private accounts counts (the private-expenses account too): a payment adds to its
category, a refund takes away from it, a split payment counts each part in its own category, and a move between your own accounts counts
for nothing. A budget that is *near* (see `finances.budgets.near-percent`) or over its limit is listed on the overview. A category with a
limit this month cannot be archived until the budget is removed, and a category that has budget rows cannot be deleted; merging a category
adds its limits to the target's, month by month. A **fixed cost** can be given a category by hand (the form offers the category of its latest
matched payment, and saves nothing until you do): for the current month, each private fixed cost of a budgeted category that is still to come is
shown as **committed** and is taken off what is left, so a budget does not look emptier than it is before the rent or the subscription is
charged; once it is paid, the payment counts as spent instead. Committed money counts towards *near* and *over*, but not towards the pace; past
months show no committed amount. The figures say how old the transactions behind them are, and are marked stale when an
account is.

### Savings goals

A goal is a target, and a date if you want one, on a savings or investment account (*Wealth*, *Add a savings goal*). There is nothing to keep up: the
progress is read from the balance. Several goals on one account are filled one after the other, the earliest date first and then the oldest goal; a goal
can also hold a fixed share of the balance. For a savings account whose balance is known for at least 60 days, a goal without a share says in which month it is reached if
the balance keeps growing as it did since the last balance of six months ago or earlier (or since the first one). *Today* shows the goals that are being filled.

### A part of a split with no category

On the split form a part can be given **No category** instead of a category (or a name it is advanced for). It is your own spending, it stays without a
category by hand, and no rule changes it: it counts under *No category* in the spending, the budgets and the reviews, and the *No category* filter of
the transactions page lists the transaction and adds up only that part. A split can be made only of such parts. The parts are in the backup and in the
CSV export (`split_no_category_parts.csv`, and the `no_category_parts` column of the transactions file).

### Advances

When you pay for someone else, mark that part of the split as **advanced for** a name (on the split form, in place of a category). An advanced part is not
your spending: it is in no category, budget, review or forecast. *Plan, Advances* lists who still owes you what, what for, since when, and the total
owed (in all and per person), with how old the figures are. When the money comes back, choose *Link money paid back* under an advance and pick the
incoming money, or open the incoming transaction and choose *This pays back an advance*: type how much of each open advance it pays back (together at most
the incoming amount; what is left counts as it would without the link, as income or as a refund); a partly paid back advance stays open for the rest. What
is linked is neither income nor a refund, and *Unlink* undoes it. An advance that will not be paid back can be *written off*: what is still owed then counts
as your spending in the month of the advance, in a private category you choose, and *Undo write-off* brings it back. Only booked money out of a private
account can be advanced, and a payment from one of your own accounts is a transfer, never a repayment. While a repayment is linked or an advance is written
off, the split it belongs to cannot change. Advances, what came back and write-offs are in the
backup and in the CSV export (`advances.csv`, `advance_settlements.csv`, and the `advances` column of the transactions file).

### Monthly review

*Today* opens with your everyday spending this month on your private accounts, per category, against your usual: the average of the twelve
months before (or as many as there are), each counted up to the same day of the month. Bills (the payments of your fixed costs, and the ones
you closed a reservation against) are a line of their own, because they do not change with a habit. Tap a category for its shops, largest
first, and a shop for its payments. A category and a shop each have a chart of the last months with your usual month marked, and *Where you
spend most* lists the shops of all categories with how often you paid there and how much each time.

Under the total is what the last seven days cost against a usual week, and a category that runs well above its usual this month says so. With a
notification channel (`docs/install.md`) both also reach your phone: the week once a week, at the day and time chosen in *Settings*, *Notifications*, and
a category once a month at most, unless it has a budget. A third message says when new repeating spending was found, such as a subscription. Each can be
switched off there.

The *Monthly review* page (`/monthly-review`) shows one month of your private accounts: the running one so far, or any earlier one with the
links above it. It opens with the spending per category against the usual and with what changed most, naming the shops behind each change.
One fold below holds the rest: income expected against received per source, the budgets, the savings rate as an amount and as a share of
income, and what still needs doing. Incoming money counts once: income linked to a source is income, incoming money with a category is a
refund in that category, and the rest is other income. From a category you also reach the transactions page with the same filters, so each
figure can be checked there. When an account is stale, was last delivered before the month ended or starts after the month began, the page
says so under the total instead of showing a confident total.

The *Forecast* page estimates the balance of the private current accounts from today's balances: one point per week to the end of this month,
then one at the end of each of the next three months, and the **lowest expected balance** with its date. It counts the income that is expected
and not yet received (repeating income on its usual day, irregular income on the last day of its month), the fixed costs still to come, each open
private reservation in full on its due date, and the rest of each budget as everyday spending. Each period opens to show what it is made of, and the
page lists what it assumed. It is an estimate: it stores nothing and changes no figure or headline number, and it is marked stale, with the reason,
when a balance or the transactions behind it are. The overview warns when the lowest point is below zero or below `finances.forecast.warn-below-euros`.

`GET /health` answers `200` with `{"status":"ok","version":"…"}` when the database is reachable, and `503` with `{"status":"unavailable","version":"…"}` otherwise.

One test class while working: `./mvnw -q test -Dtest=ClassName`.

Working on this repository with AI agents: [AGENTS.md](AGENTS.md) and [docs/workflow.md](docs/workflow.md).

### An AI assistant

*Settings, AI assistant* lets an assistant of your own, such as Claude Code, read your finances and, if you allow it, tidy them up: categories, rules, notes and
budgets. It is off until you switch it on. Every change it makes is listed on that page with a button that puts it back. It cannot move money or delete
transactions, and account numbers are left out of what it reads. How to connect one: `docs/install.md`.
