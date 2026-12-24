package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransactionTotals;
import finances.accounts.TransferService;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.categories.SpendingService;
import finances.categories.SplitParts;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.money.Rhythm;
import finances.sync.MonthlyReviewService.Review;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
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
 * The monthly review of a fictional year on a real migrated SQLite file, without the web layer (issue #120): for three different months
 * every category's spent figure is checked against the totals of the transactions page with the same filters, and what rule 1 left out is
 * what closes the gap. Fictional data only.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MonthlyReviewServiceTest {

    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";
    private static final String SUBSIDY_IBAN = "NL10SHOP0000000101";
    private static final String ALLOWANCE_IBAN = "NL80SHOP0000000102";
    private static final String SHOP_IBAN = "NL53SHOP0000000103";

    private JdbcClient jdbc;
    private AccountService accounts;
    private TransactionService transactions;
    private CategoryService categories;
    private TransferService transfers;
    private IncomeService income;
    private BudgetService budgets;
    private MonthlyReviewService reviews;
    private Account everyday;
    private Account savings;
    private Account bookkeeping;
    private long groceries;
    private long shopping;
    private long eatingOut;
    private long housing;
    private int references;
    private final Map<YearMonth, Long> refundsIn = new HashMap<>();

    /** The year is built once for the class: the tests only read it. */
    @BeforeAll
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        Clock clock = Clock.fixed(Instant.parse("2027-01-15T12:00:00Z"), ZoneOffset.UTC);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, manager);
        transfers = new TransferService(jdbc, clock, manager);
        categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), transfers);
        income = new IncomeService(jdbc, clock, accounts, transactions);
        SpendingService spending = new SpendingService(jdbc, income);
        budgets = new BudgetService(jdbc, clock, manager, accounts, transactions, 80, spending);
        reviews = new MonthlyReviewService(income, spending, budgets, transactions, accounts, categories,
                new Bills(new finances.accounts.FixedCostService(jdbc, clock, accounts, transactions),
                        new finances.accounts.ReservationService(jdbc, clock, accounts, transactions)));
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        bookkeeping = accounts.ensureBookkeepingAccount();
        groceries = id("Groceries");
        shopping = id("Shopping");
        eatingOut = id("Eating out");
        housing = id("Housing");
        aFictionalYear();
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private long deliver(Account account, String day, long cents, TransactionStatus status, String counterparty, String iban) {
        String reference = "ref-" + (++references);
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id()).query(Long.class)
                .single();
    }

    private long book(String day, long cents, String counterparty, String iban, Long category) {
        long id = deliver(everyday, day, cents, TransactionStatus.BOOKED, counterparty, iban);
        if (category != null) {
            categories.setHand(id, category);
        }
        return id;
    }

    /** A fictional year: January to December 2026 on the everyday account and the account of the private-expenses source. */
    private void aFictionalYear() {
        income.create("Monthly subsidy", IncomeKind.REPEATING, Money.parse("1000.00"), Rhythm.MONTHLY, LocalDate.of(2026, 1, 28), null,
                "Example Client BV", SUBSIDY_IBAN);
        income.create("Monthly allowance", IncomeKind.REPEATING, Money.parse("100.00"), Rhythm.MONTHLY, LocalDate.of(2026, 1, 10), null, null,
                ALLOWANCE_IBAN);
        List<DeliveredTransaction> expenses = new ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            String mm = String.format("2026-%02d", m);
            // The 28th of February is a Saturday: the subsidy arrives on the 2nd of March, and in May it was filed under Groceries by mistake.
            long subsidy = book(m == 2 ? "2026-03-02" : mm + "-28", 100000, "Example Client BV", SUBSIDY_IBAN, m == 5 ? groceries : null);
            assertThat(subsidy).isPositive();
            if (m != 7) {
                book(mm + "-10", 10000, "Sam allowance", ALLOWANCE_IBAN, null);
            }
            book(mm + "-03", -75000, "Example Landlord", null, housing);
            book(mm + "-05", -5000, "Corner Grocery", SHOP_IBAN, groceries);
            book(mm + "-18", -2345, "Corner Grocery", SHOP_IBAN, groceries);
            book(mm + "-12", -1000L * m, "Example Gym", null, eatingOut);
            if (m % 2 == 0) {
                book(mm + "-20", -999, "Example Telecom", null, null);
            }
            deliver(everyday, mm + "-25", -20000, TransactionStatus.BOOKED, "Sam Voorbeeld", SAVINGS_IBAN);
            deliver(savings, mm + "-25", 20000, TransactionStatus.BOOKED, "Sam Voorbeeld", "NL51XMPL0000000001");
            if (m == 3 || m == 9) {
                long split = book(mm + "-22", -10001, "Corner Grocery", SHOP_IBAN, null);
                categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(groceries), "33.34", ""),
                        new SplitParts.Row(String.valueOf(shopping), "33.33", ""), new SplitParts.Row(String.valueOf(eatingOut), "33.34", "")));
            }
            if (m == 4 || m == 10) {
                book(mm + "-15", 1234, "Corner Grocery", SHOP_IBAN, groceries);
                refundsIn.merge(YearMonth.of(2026, m), 1234L, Long::sum);
            }
            if (m == 6) {
                book(mm + "-16", 2500, "Alex Sample", null, null);
            }
            expenses.add(new DeliveredTransaction(LocalDate.parse(mm + "-14"), null, -1500, "EUR", "Corner Grocery", null, "Fictional private expense",
                    TransactionStatus.BOOKED, "e" + m, "raw e" + m));
            if (m == 10) {
                expenses.add(new DeliveredTransaction(LocalDate.parse(mm + "-16"), null, 500, "EUR", "Corner Grocery", null, "Fictional refund",
                        TransactionStatus.BOOKED, "r" + m, "raw r" + m));
            }
            if (m == 12) {
                deliver(everyday, "2026-12-29", -300, TransactionStatus.PENDING, "Corner Grocery", null);
            }
        }
        transactions.deliverFromBookkeeping(bookkeeping.id(), expenses, LocalDate.of(2026, 1, 1), Removal.GUARDED);
        List<Long> privateExpenses = jdbc.sql("select id from transactions where account_id = ? and reference like 'e%'")
                .param(bookkeeping.id()).query(Long.class).list();
        privateExpenses.forEach(expense -> categories.setHand(expense, shopping));
        transfers.recognise();
    }

    private Review review(String month) {
        return reviews.review(YearMonth.parse(month), Map.of());
    }

    private TransactionTotals totals(YearMonth month, Long category, TransactionFilter.Direction direction) {
        return transactions.totals(new TransactionFilter(null, null, Scope.PRIVATE, month.atDay(1), month.atEndOfMonth(), direction, null, null,
                category));
    }

    private static long cents(Money money) {
        return money.cents();
    }

    // ----- the year adds up

    @Test
    void everyCategoryAddsUpFromTheTransactionsPageForThreeMonths() {

        for (String text : new String[] {"2026-03", "2026-06", "2026-10"}) {
            YearMonth month = YearMonth.parse(text);
            Review review = review(text);
            long total = 0;
            for (MonthlyReview.Line line : review.result().lines()) {
                TransactionTotals page = totals(month, line.categoryId(), null);
                long leftOut = review.leftOut(line.categoryId()).stream().mapToLong(SpendingService.LeftOut::cents).sum();
                assertThat(line.spentCents()).as("%s in %s", line.name(), text)
                        .isEqualTo(-(cents(page.incoming()) + cents(page.outgoing())) + leftOut);
                total += line.spentCents();
            }
            TransactionTotals none = totals(month, TransactionFilter.NO_CATEGORY, null);
            long noneLeftOut = review.leftOut(null).stream().mapToLong(SpendingService.LeftOut::cents).sum();
            assertThat(review.result().noCategory().spentCents()).as("no category in %s", text)
                    .isEqualTo(-(cents(none.incoming()) + cents(none.outgoing())) + noneLeftOut);
            assertThat(review.result().totalSpentCents()).as("the total of %s is the sum of its lines", text)
                    .isEqualTo(total + review.result().noCategory().spentCents());
        }
    }

    @Test
    void theIncomingTransactionsOfAMonthAddUpToTheIncomeOfTheReview() {

        for (String text : new String[] {"2026-03", "2026-06", "2026-10"}) {
            YearMonth month = YearMonth.parse(text);
            Review review = review(text);
            long inTheReview = cents(review.income().allIncome());
            long bookedElsewhere = review.bookedInOtherMonth().stream().mapToLong(row -> cents(row.amount())).sum();
            long countsElsewhere = review.countsForOtherMonth().stream().mapToLong(row -> cents(row.amount())).sum();
            long refunds = refundsIn.getOrDefault(month, 0L);

            assertThat(cents(totals(month, null, TransactionFilter.Direction.IN).incoming())).as("incoming rows booked in %s", text)
                    .isEqualTo(inTheReview - bookedElsewhere + countsElsewhere + refunds);
        }
    }

    @Test
    void aSubsidyPaidOnThe2ndOfMarchAndMeantForFebruaryIsListedInBothMonths() {

        assertThat(review("2026-02").bookedInOtherMonth()).extracting(IncomeMonth.Received::booked, row -> cents(row.amount()))
                .containsExactly(org.assertj.core.api.Assertions.tuple(LocalDate.of(2026, 3, 2), 100000L));
        assertThat(review("2026-03").countsForOtherMonth()).extracting(IncomeMonth.Received::booked, IncomeMonth.Received::counted)
                .contains(org.assertj.core.api.Assertions.tuple(LocalDate.of(2026, 3, 2), YearMonth.of(2026, 2)));
        assertThat(review("2026-03").bookedInOtherMonth()).as("the 28th of March's payment is in March").extracting(IncomeMonth.Received::booked)
                .noneMatch(day -> day.getMonthValue() == 3 && day.getDayOfMonth() == 28);
    }

    @Test
    void incomeFilledUnderACategoryIsLeftOutOfThatCategoryAndListedThere() {

        Review may = review("2026-05");

        assertThat(may.leftOut(groceries)).hasSize(1).first().satisfies(row -> assertThat(row.cents()).isEqualTo(100000));
        assertThat(may.leftOut(null)).as("the allowance, uncategorised, counts as income and not as spending")
                .extracting(SpendingService.LeftOut::cents).contains(10000L);
        assertThat(may.result().lines()).filteredOn(line -> Objects.equals(line.categoryId(), groceries))
                .singleElement().satisfies(line -> assertThat(line.spentCents()).isEqualTo(5000 + 2345));
    }

    @Test
    void aRefundAndAnUnlinkedUncategorisedPaymentAreTreatedByRuleOne() {

        Review april = review("2026-04");
        Review june = review("2026-06");

        assertThat(april.result().lines()).filteredOn(line -> Objects.equals(line.categoryId(), groceries)).singleElement()
                .satisfies(line -> assertThat(line.spentCents()).as("the refund of 12.34 lowers groceries").isEqualTo(5000 + 2345 - 1234));
        assertThat(cents(april.income().allIncome())).as("and is not income").isEqualTo(100000 + 10000);
        assertThat(june.income().other()).extracting(row -> cents(row.amount())).containsExactly(2500L);
        assertThat(june.result().noCategory().spentCents()).as("other income is income, not a refund in no category").isEqualTo(999);
    }

    // ----- averages over the history

    @Test
    void theAverageIsOverTheMonthsSinceTheFirstBookedRowAndTwelveAtMost() {

        assertThat(review("2026-01").result().averageMonths()).isZero();
        assertThat(review("2026-02").result().averageMonths()).isEqualTo(1);
        assertThat(review("2026-03").result().averageMonths()).isEqualTo(2);
        assertThat(review("2026-12").result().averageMonths()).isEqualTo(11);
    }

    @Test
    void theAverageOfGroceriesIsTheSumOfTheEarlierMonthsDividedByTheirNumber() {

        // 2026-03 has a split part of 33.34 for groceries; January and February are 73.45 each.
        MonthlyReview.Line groceriesInMarch = review("2026-03").result().lines().stream().filter(line -> Objects.equals(line.categoryId(), groceries))
                .findFirst().orElseThrow();

        assertThat(groceriesInMarch.spentCents()).isEqualTo(7345 + 3334);
        assertThat(groceriesInMarch.averageCents()).hasValue(7345);
        assertThat(groceriesInMarch.differenceCents()).hasValue(3334);
    }

    // ----- completeness

    @Test
    void aMonthIsCompleteWhenEveryAccountIsCurrentAndCoversIt() {

        assertThat(review("2026-03").result().incomplete()).isFalse();
        assertThat(review("2026-12").result().incomplete()).isFalse();
    }

    @Test
    void aMonthBeforeTheFirstRowOfAnAccountIsIncomplete() {

        MonthlyReview.Result january = review("2026-01").result();

        assertThat(january.incomplete()).isTrue();
        assertThat(january.gaps()).extracting(MonthlyReview.Gap::accountName, MonthlyReview.Gap::why)
                .contains(org.assertj.core.api.Assertions.tuple("Everyday", MonthlyReview.Why.STARTS_LATE));
    }

    @Test
    void aStaleAccountMakesEveryMonthIncompleteAndAnAccountWithoutTransactionsDoesNot() {
        accounts.addManual("Empty", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        Map<Long, Freshness.Stale> stale = Map.of(everyday.id(), new Freshness.Stale(Freshness.Reason.SYNC_OLD, Duration.ofHours(60), null));

        MonthlyReview.Result result = reviews.review(YearMonth.of(2026, 3), stale).result();

        assertThat(result.gaps()).extracting(MonthlyReview.Gap::accountName, MonthlyReview.Gap::why)
                .containsExactly(org.assertj.core.api.Assertions.tuple("Everyday", MonthlyReview.Why.STALE));
    }

    // ----- the rest of the page

    @Test
    void theBudgetsOfTheMonthAndTheReviewInboxAreTheOnesTheirOwnPagesShow() {
        budgets.set(groceries, 40000, "EUR");

        Review december = review("2026-12");

        assertThat(december.budgets().rows()).as("a budget is set from the current month on, so December has none").isEmpty();
        assertThat(december.reviewInbox()).as("the uncategorised telecom payment, and the uncategorised rows of the month")
                .isEqualTo(transactions.reviewInboxCount(Scope.PRIVATE, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))).isPositive();
    }

    @Test
    void aMonthBeforeTheInboxStartDateKeepsItsNoCategorySumAndHasNothingLeftInTheInbox() {
        Review december = review("2026-12");
        long spent = december.result().noCategory().spentCents();
        assertThat(december.reviewInbox()).isPositive();
        try {
            jdbc.sql("update review_inbox_start set start_date = '2027-01-01' where id = 1").update();

            Review after = review("2026-12");

            assertThat(after.reviewInbox()).as("nothing of that month is asked about any more").isZero();
            assertThat(after.result().noCategory().spentCents()).as("the reviews keep summing the uncategorised rows").isEqualTo(spent);
        } finally {
            jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
        }
    }

    // ----- this month so far, and one category down to its payments (docs/decisions/spending-this-month.md)

    @Test
    void theRunningMonthIsComparedWithTheSamePartOfTheMonthsBefore() {
        // Today is the 15th of January 2027. Up to the 15th: groceries 50.00 a month, the two refunds of the 15th included (24.68 in all).
        MonthlyReviewService.SoFar soFar = reviews.soFar(Map.of());

        assertThat(soFar.any()).isTrue();
        assertThat(soFar.month()).isEqualTo(YearMonth.of(2027, 1));
        assertThat(soFar.spending().totalCents()).isZero();
        assertThat(soFar.spending().averageMonths()).isEqualTo(12);
        assertThat(soFar.spending().lines()).filteredOn(line -> Objects.equals(line.categoryId(), groceries)).singleElement()
                .satisfies(line -> assertThat(line.averageCents()).hasValue(Math.round((12 * 5000 - 2 * 1234) / 12.0)));
        assertThat(reviews.review(YearMonth.of(2027, 1), Map.of()).result().totalAverageCents()).as("the review of the running month says the same")
                .isEqualTo(soFar.spending().totalAverageCents());
    }

    @Test
    void theCounterpartiesOfEveryCategoryAddUpToItsLineInTheReview() {
        for (String text : new String[] {"2026-03", "2026-05", "2026-10"}) {
            Review review = review(text);
            List<MonthlyReview.Line> lines = new ArrayList<>(review.result().lines());
            lines.add(review.result().noCategory());
            for (MonthlyReview.Line line : lines) {
                MonthlyReviewService.CategoryMonth category = reviews.category(YearMonth.parse(text), line.categoryId(), Map.of()).orElseThrow();

                assertThat(category.line().spentCents()).as("%s in %s", line.name(), text).isEqualTo(line.spentCents());
                assertThat(category.line().averageCents()).as("%s in %s", line.name(), text).isEqualTo(line.averageCents());
                assertThat(category.payees().stream().mapToLong(payee -> payee.line().spentCents()).sum()).isEqualTo(line.spentCents());
                assertThat(category.payees().stream().flatMap(payee -> payee.payments().stream()).mapToLong(SpendingService.Payment::cents).sum())
                        .isEqualTo(-line.spentCents());
                assertThat(category.leftOut()).isEqualTo(review.leftOut(line.categoryId()));
            }
        }
    }

    @Test
    void aSplitPartIsAPaymentOfItsOwnCategoryAndOnlyThatPartCounts() {
        MonthlyReviewService.CategoryMonth eating = reviews.category(YearMonth.of(2026, 3), eatingOut, Map.of()).orElseThrow();

        assertThat(eating.payees()).extracting(payee -> payee.line().name(), payee -> payee.line().spentCents())
                .containsExactly(org.assertj.core.api.Assertions.tuple("Corner Grocery", 3334L), org.assertj.core.api.Assertions.tuple("Example Gym", 3000L));
        assertThat(eating.payees().getFirst().payments()).singleElement().satisfies(row -> assertThat(row.booked()).isEqualTo(LocalDate.of(2026, 3, 22)));
        assertThat(eating.behind()).extracting(MonthlyReview.PayeeLine::name).as("the shop that was new here did most").first().isEqualTo("Corner Grocery");
        assertThat(review("2026-03").behind(eatingOut)).as("the review names the same ones").isEqualTo(eating.behind());
    }

    @Test
    void aCategoryThatDoesNotExistIsEmptyAndOneWithoutSpendingHasNoCounterparties() {
        assertThat(reviews.category(YearMonth.of(2026, 3), 999_999L, Map.of())).isEmpty();
        assertThat(reviews.category(YearMonth.of(2027, 1), groceries, Map.of()).orElseThrow()).satisfies(category -> {
            assertThat(category.soFar()).isTrue();
            assertThat(category.payees()).isEmpty();
            assertThat(category.line().spentCents()).isZero();
        });
    }

    @Test
    void readingTheReviewStoresNothing() {
        String before = snapshot();

        review("2026-06");
        review("2026-12");
        reviews.soFar(Map.of());
        reviews.category(YearMonth.of(2026, 12), groceries, Map.of());

        assertThat(snapshot()).isEqualTo(before);
    }

    private String snapshot() {
        return jdbc.sql("select (select count(*) from transactions) || '/' || (select count(*) from transaction_category) || '/'"
                + " || (select count(*) from income_choice) || '/' || (select count(*) from budget) || '/'"
                + " || (select coalesce(sum(amount_cents), 0) from transactions)").query(String.class).single();
    }
}
