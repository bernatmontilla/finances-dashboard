package finances.dev;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.DebtKind;
import finances.accounts.DebtService;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeProposalService;
import finances.accounts.IncomeService;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.SavingsGoalService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.OwnIbanService;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.AdvanceService;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryService;
import finances.categories.SplitParts;
import finances.money.Money;
import finances.money.Rhythm;
import finances.sync.FixedCostGoalNotifier;
import finances.sync.NotificationService;
import finances.sync.WeeklyDigestNotifier;
import finances.sync.WeeklySpendingNotifier;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The fictional set the demo data folder is filled with (issue #111): six own accounts, the transactions of the last {@value #HISTORY_MONTHS} months (issue #249), categories with rules, reservations, fixed costs and an income source. Test scope only: nothing of this is in
 * the jar. Every name, IBAN and amount is from the fictional table of AGENTS.md or obviously invented, every date is counted from
 * the clock, and everything goes in through the services that own each table (docs/gotchas.md), never through SQL or the web layer.
 */
public final class DemoData {

    public static final String OWNER = "Sam Voorbeeld";
    public static final String PRIVATE_CURRENT_IBAN = "NL51XMPL0000000001";
    public static final String PRIVATE_SAVINGS_IBAN = "NL24XMPL0000000002";
    public static final String BUSINESS_CURRENT_IBAN = "NL94XMPL0000000003";
    public static final String LOAN_IBAN = "NL67XMPL0000000004";
    /** An own IBAN of the owner that is not an account here (issue #235): a savings account never linked. The same pattern as the own IBANs of the table. */
    public static final String OTHER_OWN_IBAN = "NL12XMPL0000000005";
    /** The IBAN of the gym, so that its proposal carries one (issue #567); the same pattern as the counterparty IBANs of the table, no fixed cost owns it. */
    public static final String GYM_IBAN = "NL25SHOP0000000104";
    /**
     * The IBAN the everyday account's row carries for the investments account, which has no IBAN in the dashboard (issue #612): the same pattern as
     * the own IBANs of the table, and none of the owner's own IBANs here, so the move is proposed by the name and never recognised.
     */
    public static final String INVESTMENTS_IBAN = "NL36XMPL0000000006";
    /** The name of the investments account, which the move to it carries as the counterparty name (issue #612). */
    static final String INVESTMENTS_NAME = "Investments (Sample Savings Bank)";
    public static final String LANDLORD_IBAN = "NL10SHOP0000000101";
    public static final String ENERGY_IBAN = "NL80SHOP0000000102";
    public static final String TELECOM_IBAN = "NL53SHOP0000000103";

    /**
     * A name cut off by a bank (issue #204): the start of "Example Telecom", on a payment with the IBAN of that counterparty. The page repairs it from the
     * longer name on the other rows of the same IBAN ({@code docs/decisions/113-truncated-counterparty-names.md}), and "As delivered" still shows this.
     */
    static final String CUT_OFF_NAME = "Example Telec";

    /** Every counterparty name the demo may use: the fictional table of AGENTS.md (a fictional bank too: the lender of the demo loan, issue #287). */
    public static final Set<String> NAMES = Set.of(OWNER, "Robin Example", "Corner Grocery", "Example Energy", "Example Telecom", "Example Insurance",
            "Example Landlord", "Example Gym", "Example Client BV", "Alex Sample", "Sample Savings Bank", CUT_OFF_NAME, INVESTMENTS_NAME);

    /** Every IBAN the demo may use: the own and the counterparty IBANs of the fictional table of AGENTS.md. */
    public static final Set<String> IBANS = Set.of(PRIVATE_CURRENT_IBAN, PRIVATE_SAVINGS_IBAN, BUSINESS_CURRENT_IBAN, LOAN_IBAN,
            OTHER_OWN_IBAN, INVESTMENTS_IBAN, GYM_IBAN, LANDLORD_IBAN, ENERGY_IBAN, TELECOM_IBAN);

    /** A counterparty with more than eighty characters in its name, for the pages that must cope with it. */
    static final String LONG_NAME = "Example Insurance " + "Example Insurance Policy Premium ".repeat(4).strip();

    /**
     * Months of transactions, this one included (issue #249): the yearly review compares a year with the year before only when the history starts in January of
     * that year, which is 24 months back at the latest (in January the latest reviewable year is the one that just ended), so 25 months hold it on any day.
     */
    static final int HISTORY_MONTHS = 25;

    private static final long[] GROCERY_CENTS = {1234, 2345, 4560, 6789, 1000, 3250, 890, 5500, 2000, 7815, 1550, 4210};

    private final AccountService accounts;
    private final InvestmentService investmentFlows;
    private final DebtService debtTerms;
    private final SavingsGoalService goals;
    private final JdbcClient jdbc;
    private final TransactionService transactions;
    private final CategoryService categories;
    private final AdvanceService advances;
    private final ReservationService reservations;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;
    private final IncomeService income;
    private final IncomeProposalService incomeProposals;
    private final BudgetService budgets;
    private final TransferService transfers;
    private final OwnIbanService ownIbans;
    private final CleaningService cleaning;
    private final NotificationService notifications;
    private final FixedCostGoalNotifier fixedCostGoalNotifier;
    private final WeeklyDigestNotifier digest;
    private final WeeklySpendingNotifier weeklySpending;
    private final LocalDate today;
    private final List<DeliveredTransaction> everyday = new ArrayList<>();
    private final List<DeliveredTransaction> savings = new ArrayList<>();
    private final List<DeliveredTransaction> business = new ArrayList<>();
    private final List<DeliveredTransaction> bookkeeping = new ArrayList<>();
    private final List<DeliveredTransaction> investmentRows = new ArrayList<>();
    private int counter;

    DemoData(ApplicationContext context) {
        this.accounts = context.getBean(AccountService.class);
        this.investmentFlows = context.getBean(InvestmentService.class);
        this.debtTerms = context.getBean(DebtService.class);
        this.goals = context.getBean(SavingsGoalService.class);
        this.jdbc = context.getBean(JdbcClient.class);
        this.transactions = context.getBean(TransactionService.class);
        this.categories = context.getBean(CategoryService.class);
        this.advances = context.getBean(AdvanceService.class);
        this.reservations = context.getBean(ReservationService.class);
        this.fixedCosts = context.getBean(FixedCostService.class);
        this.proposals = context.getBean(FixedCostProposalService.class);
        this.income = context.getBean(IncomeService.class);
        this.incomeProposals = context.getBean(IncomeProposalService.class);
        this.budgets = context.getBean(BudgetService.class);
        this.transfers = context.getBean(TransferService.class);
        this.ownIbans = context.getBean(OwnIbanService.class);
        this.cleaning = context.getBean(CleaningService.class);
        this.notifications = context.getBean(NotificationService.class);
        this.fixedCostGoalNotifier = context.getBean(FixedCostGoalNotifier.class);
        this.digest = context.getBean(WeeklyDigestNotifier.class);
        this.weeklySpending = context.getBean(WeeklySpendingNotifier.class);
        this.today = LocalDate.now(context.getBean(Clock.class));
    }

    /** Fills an empty database. Call it once, on a data folder of its own. */
    public static void fill(ApplicationContext context) {
        new DemoData(context).fill();
    }

    /** The transactions the demo delivers, for a test that checks them against the fictional table. */
    static List<DeliveredTransaction> everything(ApplicationContext context) {
        DemoData data = new DemoData(context);
        data.build();
        List<DeliveredTransaction> all = new ArrayList<>(data.everyday);
        all.addAll(data.savings);
        all.addAll(data.business);
        all.addAll(data.bookkeeping);
        all.addAll(data.investmentRows);
        return all;
    }

    private void fill() {
        Account current = accounts.add("Everyday (Example Bank)", Scope.PRIVATE, Kind.CURRENT, PRIVATE_CURRENT_IBAN, Source.CSV);
        Account saving = accounts.add("Savings (Sample Savings Bank)", Scope.PRIVATE, Kind.SAVINGS, PRIVATE_SAVINGS_IBAN, Source.CSV);
        Account company = accounts.add("Business (Example Bank)", Scope.BUSINESS, Kind.CURRENT, BUSINESS_CURRENT_IBAN, Source.CSV);
        Account loan = accounts.add("Loan (Sample Savings Bank)", Scope.PRIVATE, Kind.DEBT, LOAN_IBAN, Source.MANUAL);
        Account investments = accounts.add(INVESTMENTS_NAME, Scope.PRIVATE, Kind.INVESTMENT, "", Source.MANUAL);
        Account student = accounts.add("Student loan (Sample Savings Bank)", Scope.PRIVATE, Kind.DEBT, "", Source.MANUAL);

        categorise();
        build();
        transactions.deliver(current.id(), Source.CSV, everyday);
        transactions.deliver(saving.id(), Source.CSV, savings);
        transactions.deliver(company.id(), Source.CSV, business);
        transactions.deliver(investments.id(), Source.CSV, investmentRows);
        // Issue #656: the debt accounts hold no transactions of their own, but the overview dates what rests on transactions by the oldest
        // delivery of every private account in use. Without a delivery of their own it said that none had arrived, next to 19+ transactions.
        transactions.deliver(loan.id(), Source.CSV, List.of());
        transactions.deliver(student.id(), Source.CSV, List.of());
        // Issue #299: what the bookkeeping tool booked as private expenses of the business account, on the read-only account of that source.
        transactions.deliverFromBookkeeping(accounts.ensureBookkeepingAccount().id(), bookkeeping, today.minusDays(90), Removal.GUARDED);
        income.ensureBusinessPaidSource();
        // Issue #235: an own IBAN that is not an account, named by one transfer of the everyday account (see build()). Adding it recognises at once.
        ownIbans.add(OTHER_OWN_IBAN, "Pocket savings (Example Bank)", Scope.PRIVATE);
        // Issue #204: what every sync and import does after storing: the clean fields, and with them the repair of a cut-off counterparty name.
        cleaning.rederive();
        transfers.recognise();
        transfers.markTransfer(jdbc.sql("select id from transactions where description = 'Extra deposit'").query(Long.class).single());
        advance();

        accounts.addBalance(current.id(), Money.eur(245_067), today.minusDays(1));
        // Older than the limit for a savings account: the stale mark shows on the overview and the account page.
        accounts.addBalance(saving.id(), Money.eur(1_250_000), today.minusDays(100));
        accounts.addBalance(company.id(), Money.eur(1_234_567), today.minusDays(2));
        accounts.addBalance(loan.id(), Money.eur(1_500_000), today.minusDays(10));
        history(current, today.minusDays(1), 10, 73, 245_067, 2_500, 150_000);
        history(company, today.minusDays(2), 10, 73, 1_234_567, 10_000, 300_000);
        history(saving, today.minusDays(100), 30, 24, 1_250_000, 30_000, 0);
        investmentHistory(investments);
        savingsGoals(saving, investments);
        history(loan, today.minusDays(10), 30, 24, 1_500_000, -50_000, 0);
        accounts.addBalance(student.id(), Money.eur(820_000), today.minusDays(10));
        history(student, today.minusDays(10), 30, 24, 820_000, -8_000, 0);
        debtTerms(loan, student);
        linkLoanPayments(loan);

        fixedCosts.create("Rent", Scope.PRIVATE, Money.eur(95_000), Rhythm.MONTHLY, back(20, 2), "Example Landlord", LANDLORD_IBAN, null);
        fixedCosts.create("Energy", Scope.PRIVATE, Money.eur(8_500), Rhythm.MONTHLY, back(12, 2), "Example Energy", ENERGY_IBAN, null);
        // Issue #194: in a budgeted category, so early in a month, before its charge, the budgets page shows it as committed.
        fixedCosts.create("Telecom", Scope.PRIVATE, Money.eur(2_500), Rhythm.MONTHLY, back(8, 2), "Example Telecom", TELECOM_IBAN, null,
                categoryId("Subscriptions"));
        missingCharge(current);
        overdueCommittedCost();
        transferByHand();
        fixedCosts.matchPayments();
        proposals.detect();

        income.create("Salary", IncomeKind.REPEATING, Money.eur(250_000), Rhythm.MONTHLY, back(18, 2), null, "Example Client BV", null);
        // Issue #530: the payer of no rhythm (build()) is proposed as an irregular source; the salary's payer is not, it has a source.
        incomeProposals.detect();

        reservations.create("Holiday", Scope.PRIVATE, Money.eur(120_000), today.plusDays(120), false, Money.eur(30_000));
        reservations.create("Accountant", Scope.BUSINESS, Money.eur(60_000), today.plusDays(200), true, Money.eur(15_000));
        // Issue #55: the 240.00 premium booked two days ago (in build()) is the likely payment of this one, so the reservations page shows a proposal.
        reservations.create("Example Insurance yearly", Scope.PRIVATE, Money.eur(24_000), today.plusDays(5), false, null);

        categories.apply(categories.preview().fingerprint());
        suggestionHistory();
        familiarPayee();
        refundCategory();
        budget();
        // Issue #407: one sent message, through the service, so Settings shows the channel, its age and the list of what was sent. The test
        // message has no facts in it. Without a channel configured nothing is sent and nothing is stored.
        notifications.sendTest();
        // Issue #461: what the daily run of the scheduler would send about a fixed cost and a goal: a price change (Energy), a charge that did not
        // arrive (Contents insurance) and an account that is under water (Car repairs; the message is sent for each goal the account holds), and, by the data that was there already, a goal past its date.
        fixedCostGoalNotifier.check();
        // Issue #467: the weekly to-do digest, at the end, when the inbox and the proposals hold what they hold: the scheduler is off in the demo, so
        // the check is made here, through the notifier itself (it sends once per week, and nothing without a channel).
        digest.check();
        weeklySpending.check();
    }

    /**
     * A fixed cost in a budgeted category whose charge date this month has passed with no payment (issue #567), so the budgets page counts it as committed
     * and overdue: a meal box of 24.00 a month in Eating out, first due on the first of this month. No counterparty, so no payment can be matched to it. (On the
     * first day of a month its date is today, which is not overdue yet.)
     */
    private void overdueCommittedCost() {
        fixedCosts.create("Meal box", Scope.PRIVATE, Money.eur(2_400), Rhythm.MONTHLY, today.withDayOfMonth(1), null, null, null, categoryId("Eating out"));
    }

    /**
     * A fixed cost the owner marked by hand as a transfer to their own account (issue #664, #482): 50.00 a month to a savings jar at another place, so no
     * IBAN of this demo is its counterparty and only the mark makes it a transfer. Its row on the fixed costs page says so (issue #662) and the budgets do not
     * count it. First due in a few days, so it is still to come and not overdue on any day of the month.
     */
    private void transferByHand() {
        fixedCosts.create("Savings jar", Scope.PRIVATE, Money.eur(5_000), Rhythm.MONTHLY, today.plusDays(3), null, null, null, null, true);
    }

    /**
     * A confirmed fixed cost whose charge did not arrive (issue #461): 15.00 a month to Example Insurance, due ten days ago, on the everyday account (only an account with deliveries can say a charge did not arrive), with no such charge in the
     * rows (the premiums of the demo fall twenty-two days back, outside its window). The fixed cost is entered "two months ago" (written straight to the
     * table of this demo database, like the date of a goal): what closed before it was entered is not flagged as missing.
     */
    private void missingCharge(Account current) {
        FixedCost cost = fixedCosts.create("Contents insurance", Scope.PRIVATE, Money.eur(1_500), Rhythm.MONTHLY, back(10, 2), "Example Insurance", null, current.id());
        jdbc.sql("update fixed_cost set created_at = ? where id = ?")
                .params(today.minusMonths(2).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toString(), cost.id()).update();
    }

    /**
     * Money advanced for someone else (issue #156): a dinner of 90.00 for three, 30.00 of it in Eating out and 30.00 advanced for each of Robin Example
     * and Alex Sample, and 20.00 that came back from Robin Example: his advance is partly repaid (10.00 of 30.00 is still owed), Alex Sample's is open.
     */
    private void advance() {
        long dinner = jdbc.sql("select id from transactions where description = 'Dinner for three'").query(Long.class).single();
        categories.setSplit(dinner, List.of(new SplitParts.Row(String.valueOf(categoryId("Eating out")), "", "30.00", ""),
                new SplitParts.Row("", "Robin Example", "30.00", "Birthday dinner"), new SplitParts.Row("", "Alex Sample", "", "")));
        long back = jdbc.sql("select id from transactions where description = 'Dinner, my part'").query(Long.class).single();
        long robin = categories.split(dinner).orElseThrow().advances().getFirst().id();
        advances.link(back, List.of(new AdvanceService.Entry(String.valueOf(robin), "20.00")));
    }

    /**
     * The refund of the company-card purchase (issue #299) has its category by hand, Groceries like the purchase: the rules of the demo are for money out, so
     * a refund would otherwise show "No category" and lower the spending of no category.
     */
    private void refundCategory() {
        long refund = jdbc.sql("select id from transactions where reference = 'demo-exp-2'").query(Long.class).single();
        categories.setHand(refund, categoryId("Groceries"));
    }

    /**
     * The oldest private insurance premium has its category by hand (issue #310), so the newer ones in the review inbox show a suggestion: one
     * tap categorises them, and "Accept all suggestions on this page" has something to accept.
     */
    private void suggestionHistory() {
        long oldest = jdbc.sql("select t.id from transactions t join account a on a.id = t.account_id where a.scope = 'private' and t.counterparty_name = ? "
                        + "and t.booking_date = ?")
                .params("Example Insurance", back(22, 2).toString())
                .query(Long.class)
                .single();
        categories.setHand(oldest, categoryId("Insurance"));
    }

    /**
     * Eating out was chosen twice for lunches paid back to Robin Example, so the two newer ones are filed automatically: To do lists them, with other
     * categories to correct them (docs/decisions/file-familiar-payments.md).
     */
    private void familiarPayee() {
        for (int ago : new int[] {40, 26}) {
            categories.setHand(jdbc.sql("select id from transactions where description = 'Lunch' and booking_date = ?").param(today.minusDays(ago).toString())
                    .query(Long.class).single(), categoryId("Eating out"));
        }
    }

    /**
     * The terms of the two debts (issue #125), invented and round: a general loan at 4.500% with a fixed payment, and a student loan
     * with a yearly rate change and a pause of three months (no payment, the interest still counts). The balances of the two are
     * invented too, so the page shows what the lender's figure differs from the calculation by.
     */
    private void debtTerms(Account loan, Account student) {
        LocalDate first = today.withDayOfMonth(1);
        debtTerms.addTerms(loan.id(), DebtKind.GENERAL, first.minusMonths(25), 4_500, Money.eur(50_000));
        debtTerms.addTerms(student.id(), DebtKind.STUDENT, first.minusMonths(26), 2_400, Money.eur(10_000));
        debtTerms.addTerms(student.id(), null, first.minusMonths(14), 3_000, Money.eur(10_000)); // the yearly change of the rate
        debtTerms.addTerms(student.id(), null, first.minusMonths(8), 3_000, Money.zero()); // a pause of three months
        debtTerms.addTerms(student.id(), null, first.minusMonths(5), 3_000, Money.eur(10_000));
    }

    /**
     * Payments of the loan linked to transactions (issue #287): the three the owner confirmed, oldest first so that each fits the date rule.
     * The fourth, 63 days ago, stays a suggestion; its month has no linked payment, so the page names it as taken from the terms.
     */
    private void linkLoanPayments(Account loan) {
        for (int ago : new int[] {93, 33, 3}) {
            long id = jdbc.sql("select id from transactions where description = 'Monthly loan instalment' and booking_date = ?")
                    .param(today.minusDays(ago).toString()).query(Long.class).single();
            debtTerms.link(loan.id(), id);
        }
    }

    /**
     * Savings goals (issue #126): two with a share on the savings account, one that takes the whole balance of the investment account
     * and whose target date has passed (a date in the past cannot be typed in, so it is written straight to the table of this demo
     * database), and one reached goal kept as history. Amounts are round and invented.
     */
    private void savingsGoals(Account saving, Account investments) {
        goals.add(saving.id(), "New bike", Money.eur(100_000), today.plusMonths(7), Money.eur(50_000));
        goals.add(saving.id(), "Holiday fund", Money.eur(120_000), null, Money.eur(60_000));
        var reached = goals.add(saving.id(), "Winter tyres", Money.eur(40_000), today.plusDays(30), Money.eur(0));
        goals.markReached(reached.id());
        // Issue #461: a goal whose share is above what the account holds now (a balance that fell since the share was set; the service refuses such a
        // share, so it is set low and raised straight in the table of this demo database): the account is under water.
        var repairs = goals.add(saving.id(), "Car repairs", Money.eur(1_500_000), null, Money.eur(1_100_000));
        jdbc.sql("update savings_goal set share_cents = ? where id = ?").params(1_200_000, repairs.id()).update();
        var late = goals.add(investments.id(), "Pension top-up", Money.eur(500_000), today.plusDays(30), null);
        jdbc.sql("update savings_goal set target_date = ? where id = ?").params(today.minusDays(20).toString(), late.id()).update();
    }

    /**
     * Two years of an investment account (issue #124): a deposit of 100.00 every month, one withdrawal of 300.00, and a value every
     * quarter (inside the freshness limit, so the line is not broken). The values are set as a share of what was put in up to their day:
     * a gain that grows for six quarters, then a loss at the newest value. Amounts are round and invented.
     */
    private void investmentHistory(Account investments) {
        for (int month = 23; month >= 0; month--) {
            investmentFlows.addFlow(investments.id(), InvestmentFlow.Direction.DEPOSIT, Money.eur(10_000), today.minusMonths(month));
        }
        LocalDate withdrawn = today.minusMonths(10).minusDays(3);
        investmentFlows.addFlow(investments.id(), InvestmentFlow.Direction.WITHDRAWAL, Money.eur(30_000), withdrawn);
        long[] thousandths = {1_040, 1_060, 1_090, 1_120, 1_150, 1_100, 1_030, 970}; // oldest quarter first, the newest value a loss
        for (int i = 0; i < thousandths.length; i++) {
            LocalDate day = today.minusDays(5).minusMonths(3L * (thousandths.length - 1 - i));
            long putIn = 0;
            for (var flow : investmentFlows.flows(investments.id())) {
                if (!flow.date().isAfter(day)) {
                    putIn += flow.amount().cents();
                }
            }
            accounts.addBalance(investments.id(), Money.eur(putIn * thousandths[i] / 1_000), day);
        }
    }

    /**
     * Two years of balances before the newest one of an account (issue #123), so the chart of every account page has something to show. A
     * balance every {@code everyDays} days (about as often as the account would be looked at: inside its freshness limit, so the line
     * is not broken), {@code count} of them, each {@code step} cents lower than the one after it plus a repeating wobble of up to
     * {@code wobble} cents; a negative {@code step} makes the older ones higher (a loan that is paid off). The savings account has no
     * balance for four months, to show a gap (a break in the line, never a zero). Amounts are round and invented.
     */
    private void history(Account account, LocalDate newest, int everyDays, int count, long newestCents, long step, long wobble) {
        for (int i = 1; i <= count; i++) {
            if (account.kind() == Kind.SAVINGS && i >= 9 && i <= 11) {
                continue;
            }
            long cents = newestCents - i * step + (i % 3) * (wobble / 3) - wobble / 3;
            accounts.addBalance(account.id(), Money.eur(Math.max(1_000, cents)), newest.minusDays((long) i * everyDays));
        }
    }

    /**
     * Three budgets (issue #119): Groceries is made to stand at about 90 percent of its limit this month, so the page shows a budget that is
     * near and the overview lists it; Eating out and Subscriptions have room left. The limit of Groceries is worked out from what was spent
     * this month, in whole euros, so the demo is the same on any day of the month.
     */
    private void budget() {
        long groceries = categoryId("Groceries");
        budgets.set(groceries, 1_000_000, Money.EUR);
        long spent = budgets.month(budgets.thisMonth()).rows().stream().filter(row -> row.category().id() == groceries).findFirst().orElseThrow()
                .spentCents();
        // 90 percent: the limit is the spending and a ninth more, up to the next whole euro.
        budgets.set(groceries, Math.max(100, (spent * 100 / 90 / 100 + 1) * 100), Money.EUR);
        budgets.set(categoryId("Eating out"), 15_000, Money.EUR);
        budgets.set(categoryId("Subscriptions"), 4_000, Money.EUR);
    }

    private long categoryId(String name) {
        return categories.categories().stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElseThrow().id();
    }

    /** The starter categories exist already (migration 15): the demo only adds rules, and leaves the insurance rows to the review inbox. */
    private void categorise() {
        rule("Corner Grocery", "Groceries");
        rule("Example Landlord", "Housing");
        rule("Example Energy", "Energy");
        rule("Example Telecom", "Telecom");
        rule("Example Gym", "Subscriptions");
    }

    private void rule(String counterparty, String categoryName) {
        Category category = categories.categories().stream().filter(candidate -> candidate.name().equals(categoryName)).findFirst()
                .orElseThrow();
        categories.addRule(new CategoryService.RuleInput(counterparty, null, null, null, Scope.PRIVATE, TransactionFilter.Direction.OUT,
                category.id()));
    }

    /** The day {@code months} months and {@code days} days before today: always in the past, so a monthly run never ends in the future. */
    private LocalDate back(int days, int months) {
        return today.minusDays(days).minusMonths(months);
    }

    private void build() {
        for (int month = 0; month < HISTORY_MONTHS; month++) {
            everyday.add(row(back(20, month), -95_000, "Example Landlord", LANDLORD_IBAN, "Rent"));
            // Issue #461: the newest advance payment is 99.00 where the fixed cost says 85.00, so the fixed costs page flags a price change.
            everyday.add(row(back(12, month), month == 0 ? -9_900 : month >= 12 ? -7_500 : -8_500, "Example Energy", ENERGY_IBAN, "Energy advance payment"));
            everyday.add(row(back(8, month), -2_500, "Example Telecom", TELECOM_IBAN, "Phone and internet"));
            everyday.add(row(back(4, month), -3_000, "Example Gym", GYM_IBAN, "Gym membership"));
            everyday.add(row(back(18, month), 250_000, "Example Client BV", null, "Salary"));
            everyday.add(row(back(22, month), -12_345, "Example Insurance", null, "Insurance premium"));
            everyday.add(row(back(15, month), -20_000, OWNER, PRIVATE_SAVINGS_IBAN, "Monthly saving"));
            savings.add(row(back(15, month), 20_000, OWNER, PRIVATE_CURRENT_IBAN, "Monthly saving"));
            business.add(row(back(25, month), 500_000, "Example Client BV", null, "Invoice"));
            business.add(row(back(9, month), -4_500, "Example Insurance", null, "Business insurance"));
        }
        // Issue #55: the yearly premium of 240.00 that the reservation "Example Insurance yearly" waits for.
        everyday.add(row(today.minusDays(2), -24_000, "Example Insurance", null, "Yearly insurance premium"));
        // Issue #235: 40.00 to an own IBAN that has no account here (the own IBANs page); one side only, so it is a transfer with no partner row.
        everyday.add(row(today.minusDays(7), -4_000, OWNER, OTHER_OWN_IBAN, "To my pocket savings"));
        // Issue #249: groceries of the months before the three of the loop below, a tenth cheaper in the year before, so that the yearly review has a change to show.
        for (int month = 3; month < HISTORY_MONTHS; month++) {
            for (int i = 0; i < 4; i++) {
                long cents = GROCERY_CENTS[(month + i) % GROCERY_CENTS.length];
                everyday.add(row(today.minusMonths(month).minusDays(1 + 7L * i), -(month >= 12 ? cents * 9 / 10 : cents), "Corner Grocery", null, "Groceries"));
            }
        }
        // A move between two own accounts that neither bank labelled with an IBAN: no pair is recognised, so the demo shows a proposed transfer (#148).
        everyday.add(row(today.minusDays(6), -7_500, OWNER, null, "Move to the holiday pot"));
        savings.add(row(today.minusDays(5), 7_500, OWNER, null, "Move from the current account"));
        // Issue #612: a move to the investments account, which has no IBAN here: the everyday row carries the account's real IBAN and its name, the
        // other row has neither. It is proposed by the name (issue #229), never recognised, so it waits for the owner to confirm.
        everyday.add(row(today.minusDays(8), -15_000, INVESTMENTS_NAME, INVESTMENTS_IBAN, "Monthly investment"));
        investmentRows.add(row(today.minusDays(7), 15_000, OWNER, null, "From the current account"));
        // Issue #279: a deposit the owner marked as a transfer (see fill()), so the investments account shows a proposed deposit to confirm.
        investmentRows.add(row(today.minusDays(3), 10_000, OWNER, null, "Extra deposit"));
        for (int i = 0; i < 60; i++) {
            everyday.add(row(today.minusDays(1 + (i * 3) / 2), -GROCERY_CENTS[i % GROCERY_CENTS.length], "Corner Grocery", null,
                    "Groceries"));
        }
        // Issue #156: a dinner for three, partly advanced for two people, and 20.00 of it paid back by one of them.
        everyday.add(row(today.minusDays(9), -9_000, "Corner Grocery", null, "Dinner for three"));
        everyday.add(row(today.minusDays(4), 2_000, "Robin Example", null, "Dinner, my part"));
        // Lunches paid back to a friend, on no rhythm: the two oldest get their category by hand, the newer ones are filed automatically (familiarPayee()).
        for (int ago : new int[] {40, 26, 12, 5}) {
            everyday.add(row(today.minusDays(ago), -850 - ago * 10L, "Robin Example", null, "Lunch"));
        }
        // Issue #530: a payer that paid in the last three months, on no rhythm and in different amounts, so the income page proposes an irregular
        // source with the typical month (350.00) as its expected amount.
        everyday.add(row(today.minusMonths(2), 20_000, "Alex Sample", null, "Odd job"));
        everyday.add(row(today.minusMonths(1), 55_000, "Alex Sample", null, "Odd job"));
        everyday.add(row(today, 35_000, "Alex Sample", null, "Odd job"));
        // Issue #287: the monthly 500.00 to the loan, booked from the everyday account. The one three days ago (after the lender's balance) and
        // the two oldest are confirmed in fill(); the one 63 days ago is left as a suggestion, and its month is named as assumed.
        for (int ago : new int[] {93, 63, 33, 3}) {
            everyday.add(row(today.minusDays(ago), -50_000, "Sample Savings Bank", LOAN_IBAN, "Monthly loan instalment"));
        }
        // One grocery payment today, so this month has spending in Groceries whatever the day of the month is (the budget of the demo).
        everyday.add(row(today, -9_000, "Corner Grocery", null, "Groceries"));
        // The worst cases of a page: a name and a description far too long for a row, and an amount with many digits.
        everyday.add(row(today.minusDays(30), -9_999, LONG_NAME, null,
                "Policy premium " + "for a fictional insurance with a very long description that must be cut by the page and not by the data "
                        .repeat(3).strip()));
        business.add(row(today.minusDays(40), 12_345_678, "Example Client BV", null, "Large fictional invoice"));
        // Issue #204: the business pays the same telecom company, and its bank cut the name short.
        business.add(row(today.minusDays(11), -2_500, CUT_OFF_NAME, TELECOM_IBAN, "Business phone"));
        for (Expense expense : bookkeepingExpenses(today)) {
            bookkeeping.add(new DeliveredTransaction(expense.date(), null, -expense.cents(), Money.EUR, expense.counterparty(), expense.iban(),
                    expense.description(), TransactionStatus.BOOKED, expense.id(), "fictional demo expense " + expense.id()));
        }
    }

    /**
     * One private expense as the bookkeeping tool lists it (issue #299, {@code docs/contracts/private-expenses-source.md}): the amount is positive for
     * money spent and negative for a refund, as the contract says. The dashboard stores it with the sign of a bank row.
     */
    record Expense(String id, LocalDate date, long cents, String counterparty, String iban, String description) {
    }

    /**
     * The expenses of the demo's bookkeeping tool, all this month or last: a purchase paid with the company card (counted as spending and as income
     * from the business), a refund of part of a purchase, and money the business paid to the owner's own private account (an own IBAN: a transfer,
     * counted as neither). Names and IBANs are the fictional table of AGENTS.md. The same list is what the demo's fake source answers (issue #188).
     */
    static List<Expense> bookkeepingExpenses(LocalDate today) {
        return List.of(
                new Expense("demo-exp-1", today.minusDays(8), 3_850, "Corner Grocery", null, "Groceries paid with the company card"),
                new Expense("demo-exp-2", today.minusDays(3), -1_000, "Corner Grocery", null, "Refund of the groceries paid with the company card"),
                new Expense("demo-exp-3", today.minusDays(12), 25_000, OWNER, PRIVATE_CURRENT_IBAN, "Paid by the business to my private account"));
    }

    private DeliveredTransaction row(LocalDate booked, long cents, String name, String iban, String description) {
        counter++;
        return new DeliveredTransaction(booked, null, cents, Money.EUR, name, iban, description, TransactionStatus.BOOKED, "demo-" + counter,
                "fictional demo row " + counter);
    }
}
