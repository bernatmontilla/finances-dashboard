package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import finances.accounts.Account;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCost;
import finances.accounts.Kind;
import finances.accounts.Reservation;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import finances.categories.BudgetService;
import finances.categories.SpendingService;
import finances.categories.SplitParts;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Everyday spending apart from bills, and spending per counterparty over the months (docs/decisions/everyday-spending.md), on a real migrated SQLite
 * file without the web layer. Today is the 10th of March 2027. Fictional data only.
 */
class EverydaySpendingTest {

    private static final YearMonth MARCH = YearMonth.of(2027, 3);

    @TempDir
    Path folder;

    private BankHarness h;
    private ReservationService reservations;
    private MonthlyReviewService reviews;
    private Account everyday;
    private int references;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2027-03-10T12:00:00Z"));
        reservations = new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions);
        SpendingService spending = new SpendingService(h.jdbc, h.income);
        BudgetService budgets = new BudgetService(h.jdbc, h.clock, h.manager, h.accounts, h.transactions, 80, spending);
        reviews = new MonthlyReviewService(h.income, spending, budgets, h.transactions, h.accounts, h.categories, new Bills(h.fixedCosts, reservations));
        everyday = h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private long id(String category) {
        return h.categories.categories().stream().filter(c -> c.name().equals(category)).findFirst().orElseThrow().id();
    }

    private long pay(String day, long cents, String counterparty, String category) {
        String reference = "ref-" + ++references;
        h.transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, -cents, "EUR", counterparty, null,
                "Fictional", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = h.jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        if (category != null) {
            h.categories.setHand(id, id(category));
        }
        return id;
    }

    private FixedCost rent() {
        return h.fixedCosts.create("Rent", Scope.PRIVATE, Money.parse("950.00"), Rhythm.MONTHLY, LocalDate.of(2027, 1, 1), "Example Landlord", null, null);
    }

    private MonthlyReview.Line line(MonthlyReview.Spending spending, String category) {
        return spending.lines().stream().filter(line -> line.name().equals(category)).findFirst().orElseThrow();
    }

    // ----- everyday spending and bills

    @Test
    void aPaymentOfAFixedCostIsABillAndNotEverydaySpending() {
        for (String month : new String[] {"2027-01", "2027-02", "2027-03"}) {
            pay(month + "-01", 95_000, "Example Landlord", "Housing");
            pay(month + "-05", 5_000, "Corner Grocery", "Groceries");
        }
        pay("2027-03-06", 2_000, "Example Client BV", "Housing");
        rent();
        h.fixedCosts.matchPayments();

        MonthlyReviewService.SoFar soFar = reviews.soFar(Map.of());

        assertThat(soFar.hasBills()).isTrue();
        assertThat(soFar.spending().totalCents()).as("all of it, as before").isEqualTo(102_000);
        assertThat(soFar.everyday().totalCents()).isEqualTo(7_000);
        assertThat(soFar.everyday().totalAverageCents()).as("the usual is without the bills too").hasValue(5_000);
        assertThat(soFar.bills().spentCents()).isEqualTo(95_000);
        assertThat(soFar.bills().averageCents()).hasValue(95_000);
        assertThat(line(soFar.everyday(), "Housing").spentCents()).as("only what is no bill").isEqualTo(2_000);
        assertThat(soFar.everyday().totalCents() + soFar.bills().spentCents()).isEqualTo(soFar.spending().totalCents());
    }

    @Test
    void aBillThatArrivedWithoutAMatchAndTheBillOfAReservationAreBillsToo() {
        pay("2027-02-02", 95_000, "Example Landlord", "Housing");
        long insurance = pay("2027-03-03", 30_000, "Example Insurance", null);
        pay("2027-03-01", 110_000, "Example Landlord", "Housing"); // more than a tenth off: never matched, but it is the rent
        pay("2027-03-04", 1_234, "Corner Grocery", null);
        rent();
        h.fixedCosts.matchPayments();
        Reservation reservation = reservations.create("Insurance", Scope.PRIVATE, Money.parse("300.00"), LocalDate.of(2027, 3, 12), false, Money.zero());
        reservations.close(reservation.id(), insurance);

        MonthlyReviewService.SoFar soFar = reviews.soFar(Map.of());

        assertThat(soFar.bills().spentCents()).isEqualTo(140_000);
        assertThat(soFar.everyday().totalCents()).isEqualTo(1_234);
        assertThat(soFar.everyday().noCategory().spentCents()).isEqualTo(1_234);
    }

    @Test
    void withoutFixedCostsEverythingIsEverydaySpending() {
        pay("2027-02-02", 95_000, "Example Landlord", "Housing");
        pay("2027-03-02", 95_000, "Example Landlord", "Housing");

        MonthlyReviewService.SoFar soFar = reviews.soFar(Map.of());

        assertThat(soFar.hasBills()).isFalse();
        assertThat(soFar.everyday()).isEqualTo(soFar.spending());
    }

    @Test
    void aBillThatIsNotPaidYetThisMonthStillCountsInTheUsualBills() {
        pay("2027-02-02", 95_000, "Example Landlord", "Housing");
        pay("2027-03-04", 1_000, "Corner Grocery", null);
        rent();
        h.fixedCosts.matchPayments();

        assertThat(reviews.soFar(Map.of())).satisfies(soFar -> {
            assertThat(soFar.bills().spentCents()).isZero();
            assertThat(soFar.hasBills()).isTrue();
        });
        assertThat(reviews.payees(MARCH, Map.of()).bills().any()).as("the list says the same as Today").isTrue();
        assertThat(reviews.category(MARCH, id("Housing"), Map.of()).orElseThrow().bills().averageCents()).hasValue(95_000);
    }

    @Test
    void aCategorySaysHowMuchOfItIsBills() {
        pay("2027-03-01", 95_000, "Example Landlord", "Housing");
        pay("2027-03-06", 2_000, "Corner Grocery", "Housing");
        rent();
        h.fixedCosts.matchPayments();

        MonthlyReviewService.CategoryMonth housing = reviews.category(MARCH, id("Housing"), Map.of()).orElseThrow();

        assertThat(housing.line().spentCents()).isEqualTo(97_000);
        assertThat(housing.bills().spentCents()).isEqualTo(95_000);
        assertThat(housing.payees()).extracting(payee -> payee.line().name(), MonthlyReviewService.PayeeMonth::bill)
                .containsExactly(tuple("Example Landlord", true), tuple("Corner Grocery", false));
        assertThat(reviews.category(MARCH, id("Groceries"), Map.of()).orElseThrow().bills().any()).isFalse();
    }

    // ----- the months of a category

    @Test
    void theMonthsOfACategoryAreWholeMonthsWithTheUsualOfWholeMonths() {
        pay("2027-01-25", 3_000, "Corner Grocery", "Groceries");
        pay("2027-02-05", 1_000, "Corner Grocery", "Groceries");
        pay("2027-02-25", 4_000, "Corner Grocery", "Groceries");
        pay("2027-03-05", 700, "Corner Grocery", "Groceries");

        MonthlyReviewService.CategoryMonth groceries = reviews.category(MARCH, id("Groceries"), Map.of()).orElseThrow();

        assertThat(groceries.line().averageCents()).as("compared up to the 10th").hasValue(500);
        List<MonthlyReview.MonthSpent> months = groceries.months().months();
        assertThat(months).hasSize(13);
        assertThat(months.getFirst().month()).isEqualTo(YearMonth.of(2026, 3));
        assertThat(months.subList(0, 10)).as("before the first payment nothing is known").allMatch(month -> month.spentCents().isEmpty());
        assertThat(months.subList(10, 13)).extracting(MonthlyReview.MonthSpent::spentCents)
                .containsExactly(OptionalLong.of(3_000), OptionalLong.of(5_000), OptionalLong.of(700));
        assertThat(groceries.months().usualCents()).as("whole months").hasValue(4_000);
    }

    // ----- counterparties

    @Test
    void theCounterpartiesOfAMonthAreOverAllCategoriesWithoutBillsAndTheLargestFirst() {
        pay("2027-02-03", 1_000, "corner grocery", "Groceries");
        pay("2027-03-01", 95_000, "Example Landlord", "Housing");
        pay("2027-03-02", 1_500, "Example Gym", null);
        pay("2027-03-03", 1_200, "Corner Grocery", "Groceries");
        pay("2027-03-04", 1_800, "Corner Grocery", "Shopping");
        rent();
        h.fixedCosts.matchPayments();

        MonthlyReviewService.PayeesMonth found = reviews.payees(MARCH, Map.of());

        assertThat(found.payees()).extracting(payee -> payee.line().name(), payee -> payee.line().spentCents(), payee -> payee.often().times())
                .containsExactly(tuple("Corner Grocery", 3_000L, 2), tuple("Example Gym", 1_500L, 1));
        assertThat(found.everyday().totalCents()).as("they add up to everyday spending").isEqualTo(4_500);
        assertThat(found.bills().spentCents()).isEqualTo(95_000);
        assertThat(found.soFar()).isTrue();
    }

    @Test
    void howOftenIsComparedWithTheUsualUpToTheSameDay() {
        pay("2027-01-04", 1_000, "Corner Grocery", null);
        pay("2027-01-05", 2_000, "Corner Grocery", null);
        pay("2027-01-20", 9_900, "Corner Grocery", null); // after the 10th: not in the comparison
        pay("2027-02-05", 3_000, "Corner Grocery", null);
        pay("2027-03-01", 500, "Corner Grocery", null);
        pay("2027-03-02", 700, "Corner Grocery", null);
        pay("2027-03-03", 900, "Corner Grocery", null);

        MonthlyReview.Often often = reviews.payees(MARCH, Map.of()).payees().getFirst().often();

        assertThat(often).isEqualTo(new MonthlyReview.Often(3, OptionalLong.of(700), OptionalLong.of(15), OptionalLong.of(2_000)));
    }

    @Test
    void aSplitPaymentIsOneTimeAndARefundIsNone() {
        long split = pay("2027-03-03", 3_000, "Corner Grocery", null);
        h.categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(id("Groceries")), "20.00", ""),
                new SplitParts.Row(String.valueOf(id("Shopping")), "10.00", "")));
        pay("2027-03-04", -500, "Corner Grocery", "Groceries");

        MonthlyReviewService.PayeeMonth grocery = reviews.payees(MARCH, Map.of()).payees().getFirst();

        assertThat(grocery.line().spentCents()).as("the refund lowers what was spent").isEqualTo(2_500);
        assertThat(grocery.often().times()).isEqualTo(1);
        assertThat(grocery.often().eachCents()).as("and not what one time costs").hasValue(3_000);
    }

    @Test
    void oneCounterpartyHasItsMonthsAndItsPaymentsInEveryCategoryBillsIncluded() {
        pay("2027-02-25", 1_000, "Corner Grocery", "Groceries");
        pay("2027-03-03", 1_200, "CORNER  Grocery", "Groceries");
        pay("2027-03-04", 1_800, "Corner Grocery", "Shopping");
        pay("2027-03-05", 9_900, "Example Gym", "Shopping");

        MonthlyReviewService.OnePayee found = reviews.payee(MARCH, "Corner Grocery", Map.of());

        assertThat(found.payee().line().spentCents()).isEqualTo(3_000);
        assertThat(found.payee().payments()).hasSize(2);
        assertThat(found.months().months().getLast().spentCents()).hasValue(3_000);
        assertThat(found.months().months().get(11).spentCents()).hasValue(1_000);
        assertThat(found.categories()).containsEntry(id("Groceries"), "Groceries");
        assertThat(reviews.payee(YearMonth.of(2027, 1), "Corner Grocery", Map.of()).payee()).satisfies(before -> {
            assertThat(before.line().name()).isEqualTo("Corner Grocery");
            assertThat(before.payments()).isEmpty();
        });
    }

    @Test
    void aCounterpartyWithABillAndAnotherPaymentSaysHowMuchIsTheBill() {
        pay("2027-03-01", 95_000, "Example Landlord", "Housing");
        pay("2027-03-20", 1, "Example Landlord", "Housing"); // after the window of the charge, so that only one of them is the rent
        h.clock.set(Instant.parse("2027-03-25T12:00:00Z"));
        rent();
        h.fixedCosts.matchPayments();

        MonthlyReviewService.OnePayee found = reviews.payee(MARCH, "Example Landlord", Map.of());

        assertThat(found.payee().line().spentCents()).isEqualTo(95_001);
        assertThat(found.payee().bill()).isFalse();
        assertThat(found.bills().spentCents()).isEqualTo(95_000);
    }
}
