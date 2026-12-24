package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.SavingsGoalService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import finances.categories.BudgetService;
import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.Rhythm;
import finances.money.Runway;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which facts feed runway (issue #127), on a real, migrated SQLite file and the clock moved to a fixed day (10 March 2027); the rules
 * are {@code RunwayTest}. Fictional data only.
 */
class RunwayServiceTest {

    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";
    private static final String CLIENT_IBAN = "NL10SHOP0000000101";

    @TempDir
    Path folder;

    BankHarness h;
    IncomeService income;
    SavingsGoalService goals;
    RunwayService runway;
    Account everyday;
    Account savings;
    int references;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2027-03-10T12:00:00Z"));
        income = new IncomeService(h.jdbc, h.clock, h.accounts, h.transactions);
        SpendingService spending = new SpendingService(h.jdbc, income);
        BudgetService budgets = new BudgetService(h.jdbc, h.clock, h.manager, h.accounts, h.transactions, 80, spending);
        MonthlyReviewService reviews = new MonthlyReviewService(income, spending, budgets, h.transactions, h.accounts, h.categories,
                new Bills(h.fixedCosts, new finances.accounts.ReservationService(h.jdbc, h.clock, h.accounts, h.transactions)));
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        goals = new SavingsGoalService(h.jdbc, h.clock, h.accounts);
        runway = new RunwayService(h.accounts, spending, reviews, freshness, goals, budgets);
        everyday = h.accounts.addManual("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        savings = h.accounts.addManual("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private void balance(Account account, String amount, String day) {
        h.accounts.addBalance(account.id(), Money.parse(amount), LocalDate.parse(day));
    }

    private long deliver(Account account, String day, long cents, String counterparty, String iban) {
        String reference = "ref-" + (++references);
        h.transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return h.jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id()).query(Long.class)
                .single();
    }

    /** The same spending on the 15th of each of the {@code months} full months before March 2027. */
    private void spendEveryMonth(long cents, int months) {
        for (int back = 1; back <= months; back++) {
            deliver(everyday, YearMonth.of(2027, 3).minusMonths(back).atDay(15).toString(), -cents, "Example Landlord", null);
        }
    }

    private Account investment(String name, String amount) {
        Account account = h.accounts.addManual(name, Scope.PRIVATE, Kind.INVESTMENT, null);
        if (amount != null) {
            balance(account, amount, "2027-03-09");
        }
        return account;
    }

    @Test
    void savingsOver12MonthsOfSpendingGive8Point1MonthsRoundedDown() {
        balance(savings, "10000.00", "2027-03-09");
        spendEveryMonth(123_456, 12);
        deliver(everyday, "2027-03-05", -500_000, "Example Landlord", null); // this month: never in the average
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.hasSavings()).isTrue();
        assertThat(estimate.savings().status()).isEqualTo(Runway.Status.OK);
        assertThat(estimate.savings().months()).isEqualTo(12);
        assertThat(estimate.savings().averageCents()).isEqualTo(123_456);
        assertThat(estimate.savings().monthsText()).isEqualTo("8.1");
        assertThat(estimate.savingsCents().getAsLong()).isEqualTo(1_000_000);
    }

    @Test
    void investmentsAddedGiveTheSecondFigureAndLeaveTheFirstAlone() {
        balance(savings, "10000.00", "2027-03-09");
        investment("Sample Savings Bank investments", "5000.00");
        spendEveryMonth(123_456, 12);
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().monthsText()).isEqualTo("8.1");
        assertThat(estimate.withInvestments().monthsText()).isEqualTo("12.1");
        assertThat(estimate.hasInvestments()).isTrue();
    }

    @Test
    void twelveThousandOverAThousandIsExactlyTwelve() {
        balance(savings, "12000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        assertThat(runway.estimate().savings().monthsText()).isEqualTo("12.0");
    }

    @Test
    void historyOfFiveFullMonthsIsAveragedOverFive() {
        balance(savings, "5000.00", "2027-03-09");
        spendEveryMonth(100_000, 5);
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().months()).isEqualTo(5);
        assertThat(estimate.savings().monthsText()).isEqualTo("5.0");
    }

    @Test
    void historyThatStartsThisMonthGivesNoFigure() {
        balance(savings, "5000.00", "2027-03-09");
        deliver(everyday, "2027-03-02", -100_000, "Example Landlord", null);
        assertThat(runway.estimate().savings().status()).isEqualTo(Runway.Status.NO_HISTORY);
    }

    @Test
    void aTransferToSavingsIsNotSpending() {
        balance(savings, "12000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        deliver(everyday, "2027-02-25", -50_000, "Sam Voorbeeld", SAVINGS_IBAN);
        deliver(savings, "2027-02-25", 50_000, "Sam Voorbeeld", "NL51XMPL0000000001");
        h.transfers.recognise();
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().averageCents()).isEqualTo(100_000);
        assertThat(estimate.savings().monthsText()).isEqualTo("12.0");
    }

    @Test
    void aPrivateExpenseOfTheBookkeepingSourceIsSpending() {
        balance(savings, "12000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        Account bookkeeping = h.accounts.ensureBookkeepingAccount();
        h.transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(LocalDate.parse("2027-02-14"), null, -10_000, "EUR",
                "Corner Grocery", null, "Fictional private expense", TransactionStatus.BOOKED, "e1", "raw e1")), LocalDate.parse("2026-03-01"),
                Removal.GUARDED);
        assertThat(runway.estimate().savings().averageCents()).isEqualTo(100_833); // (12 x 1,000.00 + 100.00) / 12
    }

    @Test
    void aRefundLowersTheMonthAndIncomeIsNotSpending() {
        balance(savings, "12000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        long groceries = h.categories.categories().stream().filter(c -> c.name().equals("Groceries")).findFirst().orElseThrow().id();
        long refund = deliver(everyday, "2027-02-16", 1_234, "Corner Grocery", "NL53SHOP0000000103");
        h.categories.setHand(refund, groceries);
        income.create("Monthly subsidy", IncomeKind.REPEATING, Money.parse("1000.00"), Rhythm.MONTHLY, LocalDate.of(2026, 3, 28), null,
                "Example Client BV", CLIENT_IBAN);
        deliver(everyday, "2027-02-28", 100_000, "Example Client BV", CLIENT_IBAN);
        assertThat(runway.estimate().savings().averageCents()).isEqualTo(99_897); // (12 x 1,000.00 - 12.34) / 12, rounded
    }

    @Test
    void anAccountWithoutABalanceHidesTheFigureAndIsNamed() {
        spendEveryMonth(100_000, 12);
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().status()).isEqualTo(Runway.Status.UNKNOWN_BALANCE);
        assertThat(estimate.unknownSavings()).containsExactly("Sample Savings Bank savings");
    }

    @Test
    void anInvestmentWithoutAValueHidesOnlyTheSecondFigure() {
        balance(savings, "12000.00", "2027-03-09");
        investment("Sample Savings Bank investments", null);
        spendEveryMonth(100_000, 12);
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().monthsText()).isEqualTo("12.0");
        assertThat(estimate.withInvestments().status()).isEqualTo(Runway.Status.UNKNOWN_BALANCE);
        assertThat(estimate.unknownInvestments()).containsExactly("Sample Savings Bank investments");
    }

    @Test
    void archivedAndBusinessAccountsAreNotCounted() {
        balance(savings, "10000.00", "2027-03-09");
        Account old = h.accounts.addManual("Old savings", Scope.PRIVATE, Kind.SAVINGS, null);
        balance(old, "3000.00", "2027-03-09");
        h.accounts.archive(old.id());
        Account business = h.accounts.addManual("Business savings", Scope.BUSINESS, Kind.SAVINGS, null);
        balance(business, "7000.00", "2027-03-09");
        Account loan = h.accounts.addManual("Loan", Scope.PRIVATE, Kind.DEBT, null);
        balance(loan, "2000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savingsCents().getAsLong()).isEqualTo(1_000_000);
        assertThat(estimate.lines()).extracting(line -> line.account().name()).containsExactly("Sample Savings Bank savings");
    }

    @Test
    void aStaleSavingsAccountIsMarkedStaleAndStillCounted() {
        balance(savings, "10000.00", "2027-01-01"); // 68 days: past the limit of 45
        spendEveryMonth(100_000, 12);
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().shown()).isTrue();
        assertThat(estimate.savingsStale()).isTrue();
        assertThat(estimate.lines().getFirst().stale()).isPresent();
        assertThat(RunwayService.Estimate.oldest(estimate.lines())).contains(LocalDate.parse("2027-01-01"));
    }

    @Test
    void goalsAreShownButDoNotLowerTheFigure() {
        balance(savings, "10000.00", "2027-03-09");
        spendEveryMonth(123_456, 12);
        goals.add(savings.id(), "New bike", Money.parse("1000.00"), null, Money.parse("100.00"));
        goals.add(savings.id(), "Holiday fund", Money.parse("2000.00"), null, Money.parse("234.56"));
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.assignedToGoals().cents()).isEqualTo(33_456);
        assertThat(estimate.savings().monthsText()).isEqualTo("8.1");
    }

    @Test
    void theHistoryHasTwelveMonthEndsAndAGapIsNotKnownNeverZero() {
        balance(savings, "8000.00", "2026-06-30");
        balance(savings, "10000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        List<RunwayService.HistoryRow> rows = runway.estimate().history();
        assertThat(rows).hasSize(12);
        assertThat(rows.getFirst().month()).isEqualTo(YearMonth.of(2027, 2));
        assertThat(rows.getLast().month()).isEqualTo(YearMonth.of(2026, 3));
        List<String> known = new ArrayList<>();
        rows.forEach(row -> {
            if (row.savingsCents().isPresent()) {
                known.add(row.month() + " " + row.savingsCents().getAsLong());
            }
        });
        // The balance of 30 June is carried for the limit of 45 days (to mid-August); before it and after it there is no value.
        assertThat(known).containsExactlyInAnyOrder("2026-06 800000", "2026-07 800000");
        assertThat(rows.stream().filter(row -> row.savingsCents().isEmpty()).allMatch(row -> row.result().status() == Runway.Status.UNKNOWN_BALANCE))
                .isTrue();
        RunwayService.HistoryRow june = rows.stream().filter(row -> row.month().equals(YearMonth.of(2026, 6))).findFirst().orElseThrow();
        assertThat(june.result().months()).isEqualTo(4); // history starts in March 2026: March to June
        assertThat(june.result().monthsText()).isEqualTo("8.0");
    }

    @Test
    void anAccountThatStartsLateMakesTheAverageIncompleteAndSaysSo() {
        balance(savings, "10000.00", "2027-03-09");
        deliver(savings, "2026-03-02", 100, "Sam Voorbeeld", null); // history reaches back to March 2026
        Account second = h.accounts.addManual("Sample Savings Bank second", Scope.PRIVATE, Kind.CURRENT, null);
        for (int back = 1; back <= 3; back++) { // spending is only delivered for the last three months
            deliver(second, YearMonth.of(2027, 3).minusMonths(back).atDay(15).toString(), -100_000, "Example Landlord", null);
        }
        RunwayService.Estimate estimate = runway.estimate();
        assertThat(estimate.savings().months()).isEqualTo(12);
        assertThat(estimate.gaps()).extracting(gap -> gap.why().name() + " " + gap.accountName()).contains("STARTS_LATE Sample Savings Bank second");
    }

    @Test
    void withoutAGapTheAverageIsNotMarkedIncomplete() {
        balance(savings, "10000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        deliver(everyday, "2027-03-09", -100, "Example Landlord", null);
        assertThat(runway.estimate().gaps()).isEmpty();
    }

    @Test
    void theOverviewVariantLeavesOutTheHistory() {
        balance(savings, "10000.00", "2027-03-09");
        spendEveryMonth(100_000, 12);
        assertThat(runway.estimate(false).history()).isEmpty();
        assertThat(runway.estimate(false).savings().monthsText()).isEqualTo(runway.estimate().savings().monthsText());
    }

    @Test
    void withoutASavingsAccountThereIsNoRunway() {
        h.accounts.archive(savings.id());
        investment("Sample Savings Bank investments", "5000.00");
        assertThat(runway.estimate().hasSavings()).isFalse();
    }
}
