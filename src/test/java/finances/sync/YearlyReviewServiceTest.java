package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.IncomeSource;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.categories.SpendingService;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.money.Rhythm;
import finances.money.YearlyReview;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * The yearly review of a fictional year and a half (July 2025 to November 2026, today 2026-12-01) on a real migrated SQLite file, without
 * the web layer (issue #121): every counted month is the monthly review's month to the cent, and every category's figure for the year is
 * the sum of the monthly review's lines. Fictional data only.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class YearlyReviewServiceTest {

    private static final String SUBSIDY_IBAN = "NL10SHOP0000000101";
    private static final String SHOP_IBAN = "NL53SHOP0000000103";

    private JdbcClient jdbc;
    private MonthlyReviewService monthly;
    private YearlyReviewService yearly;
    private CategoryService categories;
    private TransactionService transactions;
    private IncomeService income;
    private Account everyday;
    private long groceries;
    private long housing;
    private long eatingOut;
    private int references;
    private long groceryPurchases2026;

    @BeforeAll
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        AccountService accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, manager);
        TransferService transfers = new TransferService(jdbc, clock, manager);
        categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), transfers);
        income = new IncomeService(jdbc, clock, accounts, transactions);
        SpendingService spending = new SpendingService(jdbc, income);
        BudgetService budgets = new BudgetService(jdbc, clock, manager, accounts, transactions, 80, spending);
        monthly = new MonthlyReviewService(income, spending, budgets, transactions, accounts, categories,
                new Bills(new finances.accounts.FixedCostService(jdbc, clock, accounts, transactions),
                        new finances.accounts.ReservationService(jdbc, clock, accounts, transactions)));
        yearly = new YearlyReviewService(income, spending, budgets, accounts, categories, monthly);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        groceries = id("Groceries");
        housing = id("Housing");
        eatingOut = id("Eating out");
        aYearAndAHalf();
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private long book(String day, long cents, String counterparty, String iban, Long category) {
        String reference = "ref-" + (++references);
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty,
                iban, "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, everyday.id()).query(Long.class)
                .single();
        if (category != null) {
            categories.setHand(id, category);
        }
        return id;
    }

    /** July 2025 to November 2026. The subsidy of January 2026 was paid on the 30th of December 2025 and linked by hand to January. */
    private void aYearAndAHalf() {
        IncomeSource subsidy = income.create("Monthly subsidy", IncomeKind.REPEATING, Money.parse("1000.00"), Rhythm.MONTHLY,
                LocalDate.of(2025, 7, 28), null, "Example Client BV", SUBSIDY_IBAN);
        for (YearMonth month = YearMonth.of(2025, 7); !month.isAfter(YearMonth.of(2026, 11)); month = month.plusMonths(1)) {
            String mm = month.toString();
            if (month.equals(YearMonth.of(2025, 12))) {
                long early = book("2025-12-30", 100000, "Example Client BV", SUBSIDY_IBAN, null);
                income.link(early, subsidy.id(), YearMonth.of(2026, 1));
            } else if (!month.equals(YearMonth.of(2026, 1))) {
                book(mm + "-28", 100000, "Example Client BV", SUBSIDY_IBAN, null);
            }
            int n = month.getMonthValue() + (month.getYear() - 2025) * 12;
            book(mm + "-03", -75000, "Example Landlord", null, housing);
            long groceryOne = -5000 - 100L * n;
            book(mm + "-05", groceryOne, "Corner Grocery", SHOP_IBAN, groceries);
            if (month.getYear() == 2026) {
                groceryPurchases2026 += -groceryOne;
            }
            book(mm + "-12", -1000L * (n % 5 + 1), "Example Gym", null, eatingOut);
            if (month.getMonthValue() % 2 == 0) {
                book(mm + "-20", -999, "Example Telecom", null, null);
            }
            if (month.equals(YearMonth.of(2026, 4))) {
                book(mm + "-15", 1234, "Corner Grocery", SHOP_IBAN, groceries);
            }
        }
    }

    private static YearMonth ym(int year, int month) {
        return YearMonth.of(year, month);
    }

    private static List<YearMonth> counted(int year) {
        List<YearMonth> months = new java.util.ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            YearMonth month = ym(year, m);
            if (!month.isBefore(ym(2025, 7)) && !month.isAfter(ym(2026, 11))) {
                months.add(month);
            }
        }
        return months;
    }

    // ----- the months are the monthly reviews' months

    @Test
    void theLastMonthIsTheLastFullOneOrDecember() {

        assertThat(yearly.lastMonth(2026)).isEqualTo(ym(2026, 11));
        assertThat(yearly.lastMonth(2025)).isEqualTo(ym(2025, 12));
    }

    @Test
    void everyCountedMonthIsTheMonthlyReviewsMonthToTheCent() {

        for (int year : new int[] {2025, 2026}) {
            YearlyReview.Result result = yearly.review(year, Map.of()).result();
            assertThat(result.months().stream().filter(YearlyReview.MonthRow::counted).map(YearlyReview.MonthRow::month).toList())
                    .isEqualTo(counted(year));
            for (YearlyReview.MonthRow row : result.months()) {
                if (!row.counted()) {
                    continue;
                }
                MonthlyReviewService.Review review = monthly.review(row.month(), Map.of());
                assertThat(row.incomeCents()).as("income of %s", row.month()).isEqualTo(review.result().incomeCents());
                assertThat(row.spentCents()).as("spending of %s", row.month()).isEqualTo(review.result().totalSpentCents());
            }
        }
    }

    @Test
    void everyCategoryOfTheYearIsTheSumOfTheMonthlyReviewsLines() {

        for (int year : new int[] {2025, 2026}) {
            YearlyReview.Result result = yearly.review(year, Map.of()).result();
            for (YearlyReview.Line line : result.categories()) {
                long sum = 0;
                for (YearMonth month : counted(year)) {
                    sum += monthly.review(month, Map.of()).result().lines().stream().filter(l -> Objects.equals(l.categoryId(), line.categoryId()))
                            .mapToLong(MonthlyReview.Line::spentCents).sum();
                }
                assertThat(line.spentCents()).as("%s in %d", line.name(), year).isEqualTo(sum);
            }
            long noCategory = counted(year).stream().mapToLong(month -> monthly.review(month, Map.of()).result().noCategory().spentCents()).sum();
            assertThat(result.noCategory().spentCents()).isEqualTo(noCategory);
            assertThat(result.spentCents()).isEqualTo(result.months().stream().mapToLong(YearlyReview.MonthRow::spentCents).sum());
        }
    }

    // ----- what counts

    @Test
    void aRefundUnderACategoryLowersItsFigureForTheYear() {
        YearlyReview.Line line = yearly.review(2026, Map.of()).result().categories().stream().filter(l -> Objects.equals(l.categoryId(), groceries))
                .findFirst().orElseThrow();

        assertThat(line.spentCents()).isEqualTo(groceryPurchases2026 - 1234);
    }

    @Test
    void incomeLinkedToASourceIsIncomeAndNotSpendingAndCountsForTheMonthItWasMeantFor() {
        YearlyReview.Result y2025 = yearly.review(2025, Map.of()).result();
        YearlyReview.Result y2026 = yearly.review(2026, Map.of()).result();

        YearlyReview.MonthRow december = y2025.months().get(11);
        YearlyReview.MonthRow january = y2026.months().get(0);
        assertThat(december.incomeCents()).as("paid on the 30th of December, meant for January").isZero();
        assertThat(january.incomeCents()).isEqualTo(100000);
        // No category holds the subsidy: only the telecom payments (9.99 in each even month) are in it.
        assertThat(y2026.noCategory().spentCents()).isEqualTo(999L * 5);
        assertThat(y2026.sources()).singleElement().satisfies(source -> {
            assertThat(source.name()).isEqualTo("Monthly subsidy");
            assertThat(source.receivedCents()).isEqualTo(100000L * 11);
            assertThat(source.expectedCents()).hasValue(100000L * 11);
        });
        assertThat(y2026.incomeCents()).isEqualTo(100000L * 11);
        assertThat(y2026.otherIncomeCents()).isZero();
    }

    // ----- the history

    @Test
    void theHistoryDecidesWhichMonthsCountAndWhatTheYearBeforeAllows() {
        YearlyReview.Result y2025 = yearly.review(2025, Map.of()).result();
        YearlyReview.Result y2026 = yearly.review(2026, Map.of()).result();

        assertThat(y2025.countedMonths()).isEqualTo(6);
        assertThat(y2025.startsIn()).hasValue(ym(2025, 7));
        assertThat(y2025.before()).isEqualTo(YearlyReview.Before.NONE);
        assertThat(y2025.yearOver()).isTrue();
        assertThat(y2026.countedMonths()).isEqualTo(11);
        assertThat(y2026.yearOver()).isFalse();
        assertThat(y2026.before()).isEqualTo(YearlyReview.Before.PARTLY);
        assertThat(y2026.beforeFrom()).hasValue(ym(2025, 7));
        assertThat(y2026.categories()).allSatisfy(line -> assertThat(line.previousCents()).isEmpty());
    }

    @Test
    void anAccountThatIsStaleMakesTheYearIncomplete() {
        Map<Long, finances.money.Freshness.Stale> stale = Map.of(everyday.id(),
                new finances.money.Freshness.Stale(finances.money.Freshness.Reason.SYNC_OLD, java.time.Duration.ofHours(60), null));

        YearlyReview.Result result = yearly.review(2026, stale).result();

        assertThat(result.gaps()).extracting(MonthlyReview.Gap::accountName, MonthlyReview.Gap::why)
                .contains(org.assertj.core.api.Assertions.tuple("Everyday", MonthlyReview.Why.STALE));
    }

    @Test
    void readingTheReviewStoresNothing() {
        String before = snapshot();

        yearly.review(2025, Map.of());
        yearly.review(2026, Map.of());

        assertThat(snapshot()).isEqualTo(before);
    }

    private String snapshot() {
        return jdbc.sql("select (select count(*) from transactions) || '/' || (select count(*) from transaction_category) || '/'"
                + " || (select count(*) from income_choice) || '/' || (select count(*) from budget) || '/'"
                + " || (select coalesce(sum(amount_cents), 0) from transactions)").query(String.class).single();
    }
}
