package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.BookkeepingDeliveryReport;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostBasis;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.money.Money;
import finances.money.Rhythm;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.BudgetException.Reason;
import finances.categories.BudgetHistory.Step;
import finances.categories.BudgetProgress.Pace;
import finances.categories.BudgetService.BudgetMonth;
import finances.categories.BudgetService.BudgetRow;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * Budgets on a real migrated SQLite file, without the web layer (issue #119): which limit applies in a month, what counts as spent, and
 * what merge, archive and delete do with the rows. The clock is moved by the tests, so the same data is seen on the 10th, the 25th and
 * after the month ends. Fictional data only.
 */
class BudgetServiceTest {

    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";

    /** A clock the test moves: it is always midday UTC on the day it is set to. */
    private static final class MovingClock extends Clock {
        private Instant now = Instant.parse("2026-11-10T12:00:00Z");

        void set(String day) {
            now = LocalDate.parse(day).atTime(12, 0).toInstant(ZoneOffset.UTC);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Runs a hook just before the next write transaction begins: where a concurrent change is slipped in. */
    private static final class HookedManager extends DataSourceTransactionManager {
        Runnable beforeNextBegin;

        HookedManager(SQLiteDataSource dataSource) {
            super(dataSource);
        }

        @Override
        protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
            Runnable hook = beforeNextBegin;
            beforeNextBegin = null;
            if (hook != null) {
                hook.run();
            }
            super.doBegin(transaction, definition);
        }
    }

    private final MovingClock clock = new MovingClock();
    private JdbcClient jdbc;
    private HookedManager manager;
    private AccountService accounts;
    private TransactionService transactions;
    private TransferService transfers;
    private CategoryService categories;
    private BudgetService budgets;
    private IncomeService income;
    private FixedCostService fixedCosts;
    private Account everyday;
    private Account savings;
    private Account company;
    private long groceries;
    private long shopping;
    private long eatingOut;
    private long businessCosts;
    private int references;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new HookedManager(dataSource);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, manager);
        transfers = new TransferService(jdbc, clock, manager);
        categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), transfers, 500);
        budgets = new BudgetService(jdbc, clock, manager, accounts, transactions, 80);
        income = new IncomeService(jdbc, clock, accounts, transactions);
        fixedCosts = new FixedCostService(jdbc, clock, accounts, transactions);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        groceries = id("Groceries");
        shopping = id("Shopping");
        eatingOut = id("Eating out");
        businessCosts = id("Business costs");
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private static YearMonth month(String text) {
        return YearMonth.parse(text);
    }

    /** A booked payment of {@code cents} (negative: money out) on {@code account}, in {@code category}; returns the transaction id. */
    private long book(Account account, String day, long cents, long category) {
        long id = deliver(account, day, cents, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.setHand(id, category);
        return id;
    }

    private long deliver(Account account, String day, long cents, TransactionStatus status, String counterparty, String iban) {
        String reference = "ref-" + (++references);
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id()).query(Long.class)
                .single();
    }

    private BudgetRow row(long category, String month) {
        return budgets.month(month(month)).rows().stream().filter(r -> r.category().id() == category).findFirst().orElseThrow();
    }

    private boolean budgeted(long category, String month) {
        return budgets.month(month(month)).rows().stream().anyMatch(r -> r.category().id() == category);
    }

    private long spent(long category, String month) {
        return row(category, month).spentCents();
    }

    private long rows() {
        return jdbc.sql("select count(*) from budget").query(Long.class).single();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        long before = rows();
        assertThatThrownBy(call).isInstanceOfSatisfying(BudgetException.class, e -> assertThat(e.reason()).isEqualTo(reason));
        assertThat(rows()).as("nothing is stored when a budget is refused").isEqualTo(before);
    }

    // ----- which limit applies in a month

    @Test
    void aLimitAppliesFromTheMonthItWasSetInAndInEveryLaterMonth() {
        clock.set("2026-10-05");
        budgets.set(groceries, 40000, "EUR");

        assertThat(budgeted(groceries, "2026-09")).as("before the budget: none").isFalse();
        assertThat(row(groceries, "2026-10").limitCents()).isEqualTo(40000);
        clock.set("2027-03-01");
        assertThat(row(groceries, "2026-10").limitCents()).isEqualTo(40000);
        assertThat(row(groceries, "2027-03").limitCents()).isEqualTo(40000);
    }

    @Test
    void aChangeAppliesFromItsMonthOnAndLeavesEarlierMonthsAlone() {
        clock.set("2026-10-05");
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-11-02");
        budgets.set(groceries, 30000, "EUR");

        assertThat(row(groceries, "2026-10").limitCents()).isEqualTo(40000);
        assertThat(row(groceries, "2026-11").limitCents()).isEqualTo(30000);
    }

    @Test
    void changingTwiceInOneMonthKeepsOneRowHoldingTheLastValue() {
        clock.set("2026-10-05");
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-11-02");
        budgets.set(groceries, 30000, "EUR");
        clock.set("2026-11-20");
        budgets.set(groceries, 35000, "EUR");

        assertThat(budgets.steps(groceries)).containsExactly(new Step(month("2026-10"), 40000L), new Step(month("2026-11"), 35000L));
        assertThat(row(groceries, "2026-10").limitCents()).isEqualTo(40000);
    }

    @Test
    void removingAppliesFromItsMonthOnAndKeepsTheMonthsBefore() {
        clock.set("2026-10-05");
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-11-02");
        budgets.set(groceries, 30000, "EUR");
        clock.set("2026-12-03");
        budgets.remove(groceries);

        assertThat(budgeted(groceries, "2026-12")).isFalse();
        clock.set("2027-02-01");
        assertThat(budgeted(groceries, "2027-02")).as("and in every later month").isFalse();
        assertThat(row(groceries, "2026-10").limitCents()).isEqualTo(40000);
        assertThat(row(groceries, "2026-11").limitCents()).isEqualTo(30000);
        assertThat(budgets.steps(groceries)).last().isEqualTo(new Step(month("2026-12"), null));
    }

    @Test
    void aBudgetCanBeSetAgainAfterItWasRemoved() {
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-12-01");
        budgets.remove(groceries);
        clock.set("2027-01-01");
        budgets.set(groceries, 20000, "EUR");

        assertThat(budgeted(groceries, "2026-12")).isFalse();
        assertThat(row(groceries, "2027-01").limitCents()).isEqualTo(20000);
        assertThat(row(groceries, "2026-11").limitCents()).isEqualTo(40000);
    }

    @Test
    void removingABudgetThatIsNotThereIsRefused() {
        refuse(Reason.NO_BUDGET, () -> budgets.remove(groceries));
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-12-01");
        budgets.remove(groceries);
        refuse(Reason.NO_BUDGET, () -> budgets.remove(groceries));
        refuse(Reason.NOT_FOUND, () -> budgets.remove(99999));
    }

    @Test
    void aFutureMonthShowsNothingAndOffersNoCategory() {
        budgets.set(groceries, 40000, "EUR");

        BudgetMonth december = budgets.month(month("2026-12"));

        assertThat(december.isFuture()).isTrue();
        assertThat(december.rows()).isEmpty();
        assertThat(december.available()).isEmpty();
    }

    // ----- a limit for a month that has not begun (issue #199)

    @Test
    void aLimitSetForAFutureMonthChangesNothingUntilThatMonthBegins() {
        clock.set("2026-10-05");
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-11-10");

        budgets.set(groceries, 30000, "EUR", month("2027-02"));

        assertThat(row(groceries, "2026-11").limitCents()).as("this month keeps its limit").isEqualTo(40000);
        assertThat(budgets.limitIn(groceries, month("2027-01")).getAsLong()).isEqualTo(40000);
        assertThat(budgets.limitIn(groceries, month("2027-02")).getAsLong()).isEqualTo(30000);
        assertThat(budgets.limitIn(groceries, month("2027-06")).getAsLong()).as("and in every later month").isEqualTo(30000);
        assertThat(budgets.planned()).singleElement().satisfies(p -> {
            assertThat(p.category().id()).isEqualTo(groceries);
            assertThat(p.from()).isEqualTo(month("2027-02"));
            assertThat(p.limitCents()).isEqualTo(30000L);
        });
        clock.set("2027-02-01");
        assertThat(row(groceries, "2027-02").limitCents()).as("when it begins it is the limit of the month").isEqualTo(30000);
        assertThat(budgets.planned()).as("and is no longer planned").isEmpty();
    }

    @Test
    void aCategoryWithOnlyAFutureLimitHasNoRowYetAndIsStillOffered() {
        budgets.set(groceries, 30000, "EUR", month("2027-01"));

        BudgetMonth now = budgets.month(month("2026-11"));

        assertThat(now.rows()).isEmpty();
        assertThat(now.available()).extracting(Category::id).contains(groceries);
        assertThat(budgets.limitsIn(month("2026-12"))).isEmpty();
        assertThat(budgets.limitsIn(month("2027-01"))).singleElement().satisfies(l -> {
            assertThat(l.category().id()).isEqualTo(groceries);
            assertThat(l.limitCents()).isEqualTo(30000);
        });
    }

    @Test
    void aMonthBeforeThisOneIsRefusedAndOneMoreThanTwoYearsAheadIsRefused() {
        refuse(Reason.MONTH_PAST, () -> budgets.set(groceries, 40000, "EUR", month("2026-10")));
        refuse(Reason.MONTH_TOO_FAR, () -> budgets.set(groceries, 40000, "EUR", month("2028-12")));
        budgets.set(groceries, 40000, "EUR", month("2028-11"));
        assertThat(rows()).isOne();
        budgets.set(groceries, 50000, "EUR", month("2026-11"));
        assertThat(budgets.steps(groceries)).as("this month is allowed: it is the ordinary set").hasSize(2);
    }

    @Test
    void plannedLimitsAreCheckedLikeAnyLimitAndSettingTheSameMonthTwiceKeepsTheLastValue() {
        refuse(Reason.LIMIT_ZERO, () -> budgets.set(groceries, 0, "EUR", month("2027-01")));
        refuse(Reason.NOT_EURO, () -> budgets.set(groceries, 100, "USD", month("2027-01")));
        refuse(Reason.BUSINESS_ONLY, () -> budgets.set(businessCosts, 100, "EUR", month("2027-01")));
        refuse(Reason.NOT_FOUND, () -> budgets.set(99999, 100, "EUR", month("2027-01")));

        budgets.set(groceries, 30000, "EUR", month("2027-01"));
        budgets.set(groceries, 35000, "EUR", month("2027-01"));

        assertThat(budgets.steps(groceries)).containsExactly(new Step(month("2027-01"), 35000L));
    }

    @Test
    void aPlannedLimitCanBeTakenBackAndNothingElseCanBeDeletedThatWay() {
        budgets.set(groceries, 40000, "EUR");
        budgets.set(groceries, 30000, "EUR", month("2027-01"));

        budgets.cancelPlanned(groceries, month("2027-01"));

        assertThat(budgets.steps(groceries)).containsExactly(new Step(month("2026-11"), 40000L));
        assertThat(budgets.planned()).isEmpty();
        refuse(Reason.NO_BUDGET, () -> budgets.cancelPlanned(groceries, month("2027-01")));
        refuse(Reason.MONTH_PAST, () -> budgets.cancelPlanned(groceries, month("2026-11")));
        refuse(Reason.MONTH_PAST, () -> budgets.cancelPlanned(groceries, month("2026-09")));
        refuse(Reason.NOT_FOUND, () -> budgets.cancelPlanned(99999, month("2027-01")));
        assertThat(budgets.steps(groceries)).as("this month's row is still there").hasSize(1);
    }

    @Test
    void aPlannedRemovalIsListedAndEndsTheBudgetFromThatMonth() {
        budgets.set(groceries, 40000, "EUR");
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2027-03', null, 'EUR', '2026-11-10T12:00:00Z')")
                .param(groceries).update();

        assertThat(budgets.planned()).singleElement().satisfies(p -> assertThat(p.isRemoval()).isTrue());
        assertThat(budgets.limitsIn(month("2027-02"))).hasSize(1);
        assertThat(budgets.limitsIn(month("2027-03"))).isEmpty();
    }

    // ----- what is refused

    @Test
    void aLimitThatIsNotAnAmountAboveZeroInEuroIsRefusedWithItsOwnReasonAndNothingIsStored() {
        refuse(Reason.LIMIT_ZERO, () -> budgets.set(groceries, 0, "EUR"));
        refuse(Reason.LIMIT_NEGATIVE, () -> budgets.set(groceries, -100, "EUR"));
        refuse(Reason.NOT_EURO, () -> budgets.set(groceries, 40000, "USD"));
        refuse(Reason.LIMIT_TOO_LARGE, () -> budgets.set(groceries, BudgetService.MAX_LIMIT_CENTS + 1, "EUR"));
        refuse(Reason.NOT_FOUND, () -> budgets.set(99999, 40000, "EUR"));
        assertThat(rows()).isZero();
    }

    @Test
    void anArchivedCategoryAndABusinessOnlyCategoryAreRefusedWithTheirOwnReasons() {
        long archived = categories.add("Old habits", Scope.PRIVATE).id();
        categories.archive(archived);

        refuse(Reason.ARCHIVED, () -> budgets.set(archived, 40000, "EUR"));
        refuse(Reason.BUSINESS_ONLY, () -> budgets.set(businessCosts, 40000, "EUR"));
        assertThat(rows()).isZero();
    }

    @Test
    void aCategoryArchivedBetweenTheCheckAndTheWriteStopsTheBudgetAndStoresNothing() {
        long pets = categories.add("Pets", Scope.PRIVATE).id();
        manager.beforeNextBegin = () -> jdbc.sql("update category set archived = 1 where id = ?").param(pets).update();

        refuse(Reason.ARCHIVED, () -> budgets.set(pets, 5000, "EUR"));

        assertThat(budgets.steps(pets)).isEmpty();
    }

    @Test
    void theGuardedWriteStoresARowOnlyForAnActivePrivateOrBothScopeCategory() {
        String now = "2026-11-10T12:00:00Z";
        assertThat(BudgetRows.putIfActive(jdbc, groceries, month("2026-11"), 100, now)).isEqualTo(1);
        assertThat(BudgetRows.putIfActive(jdbc, groceries, month("2026-11"), 200, now)).as("replaces the row of the month").isEqualTo(1);
        assertThat(budgets.steps(groceries)).containsExactly(new Step(month("2026-11"), 200L));
        assertThat(BudgetRows.putIfActive(jdbc, businessCosts, month("2026-11"), 100, now)).isZero();
        jdbc.sql("update category set archived = 1 where id = ?").param(shopping).update();
        assertThat(BudgetRows.putIfActive(jdbc, shopping, month("2026-11"), 100, now)).isZero();
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void mergingRewritesOnlyTheMonthsWhoseLimitChanged() {
        clock.set("2026-09-02");
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-11-02");
        budgets.set(groceries, 30000, "EUR");
        clock.set("2026-10-02");
        budgets.set(shopping, 10000, "EUR");
        jdbc.sql("update budget set set_at = 'untouched'").update();

        categories.merge(shopping, groceries);

        assertThat(jdbc.sql("select from_month || '=' || set_at from budget where category_id = ? order by from_month").param(groceries)
                .query(String.class).list()).as("2026-09 is the same, 2026-10 is new, 2026-11 changed")
                .satisfies(list -> {
                    assertThat(list.get(0)).isEqualTo("2026-09=untouched");
                    assertThat(list.get(1)).startsWith("2026-10=2026-");
                    assertThat(list.get(2)).startsWith("2026-11=2026-");
                });
        assertThat(budgets.steps(groceries)).extracting(Step::limitCents).containsExactly(40000L, 50000L, 40000L);
    }

    @Test
    void theLargestLimitIsAcceptedAndItsFiguresStayInRange() {
        budgets.set(groceries, BudgetService.MAX_LIMIT_CENTS, "EUR");
        book(everyday, "2026-11-03", -1234, groceries);

        assertThat(row(groceries, "2026-11").progress().percent()).isZero();
    }

    @Test
    void theNearPercentMustBeFromOneToOneHundred() {
        for (int bad : new int[] {0, -5, 101}) {
            assertThatThrownBy(() -> new BudgetService(jdbc, clock, manager, accounts, transactions, bad))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("finances.budgets.near-percent");
        }
        assertThat(new BudgetService(jdbc, clock, manager, accounts, transactions, 1).nearPercent()).isEqualTo(1);
        assertThat(new BudgetService(jdbc, clock, manager, accounts, transactions, 100).nearPercent()).isEqualTo(100);
    }

    // ----- rule 1 (issue #120): an incoming row counts exactly once

    @Test
    void aCategorisedRefundLowersWhatWasSpentInItsCategory() {
        budgets.set(groceries, 40000, "EUR");
        book(everyday, "2026-11-03", -5000, groceries);
        long refund = deliver(everyday, "2026-11-09", 1234, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.setHand(refund, groceries);

        assertThat(spent(groceries, "2026-11")).isEqualTo(5000 - 1234);
    }

    @Test
    void aPaymentLinkedToAnIncomeSourceDoesNotLowerTheCategoryItWasGiven() {
        budgets.set(groceries, 40000, "EUR");
        income.create("Monthly subsidy", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", "NL53SHOP0000000103");
        long payment = deliver(everyday, "2026-11-09", 123456, TransactionStatus.BOOKED, "Example Client BV", "NL53SHOP0000000103");
        categories.setHand(payment, groceries);
        long byHand = deliver(everyday, "2026-11-10", 5000, TransactionStatus.BOOKED, "Robin Example", null);
        categories.setHand(byHand, groceries);
        income.link(byHand, income.sources().getFirst().id(), month("2026-11"));

        assertThat(spent(groceries, "2026-11")).isZero();
    }

    @Test
    void aCategoryWhoseOnlyRowIsUnlinkedIncomingMoneyShowsANegativeSpentFigure() {
        budgets.set(shopping, 10000, "EUR");
        long payment = deliver(everyday, "2026-11-09", 2500, TransactionStatus.BOOKED, "Robin Example", null);
        categories.setHand(payment, shopping);

        assertThat(spent(shopping, "2026-11")).isEqualTo(-2500);
    }

    @Test
    void anUncategorisedIncomingRowIsOtherIncomeAndLowersNoCategory() {
        budgets.set(groceries, 40000, "EUR");
        deliver(everyday, "2026-11-09", 2500, TransactionStatus.BOOKED, "Robin Example", null);

        assertThat(spent(groceries, "2026-11")).isZero();
        assertThat(new SpendingService(jdbc, income).spent(month("2026-11"))).doesNotContainKey(null);
    }

    // ----- what counts as spent

    @Test
    void aBothScopeCategoryCanGetABudgetAndOnlyPrivateAccountsCountTowardIt() {
        budgets.set(eatingOut, 15000, "EUR");
        book(everyday, "2026-11-03", -2000, eatingOut);
        book(company, "2026-11-03", -9900, eatingOut);

        assertThat(spent(eatingOut, "2026-11")).isEqualTo(2000);
    }

    @Test
    void aSplitPaymentAddsEachPartToItsOwnCategory() {
        budgets.set(groceries, 40000, "EUR");
        budgets.set(shopping, 20000, "EUR");
        long payment = deliver(everyday, "2026-11-04", -10000, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(payment, List.of(new SplitParts.Row(String.valueOf(groceries), "60.00", ""),
                new SplitParts.Row(String.valueOf(shopping), "40.00", "")));

        assertThat(spent(groceries, "2026-11")).isEqualTo(6000);
        assertThat(spent(shopping, "2026-11")).isEqualTo(4000);
    }

    @Test
    void aSplitRowCountsOnlyItsPartsNotTheCategoryUnderneath() {
        budgets.set(groceries, 40000, "EUR");
        budgets.set(shopping, 20000, "EUR");
        long payment = book(everyday, "2026-11-04", -10000, groceries);
        categories.setSplit(payment, List.of(new SplitParts.Row(String.valueOf(shopping), "70.00", ""),
                new SplitParts.Row(String.valueOf(shopping), "30.00", "")));

        assertThat(spent(groceries, "2026-11")).as("the hand choice stays underneath but the split decides").isZero();
        assertThat(spent(shopping, "2026-11")).isEqualTo(10000);

        categories.removeSplit(payment);
        assertThat(spent(groceries, "2026-11")).isEqualTo(10000);
        assertThat(spent(shopping, "2026-11")).isZero();
    }

    @Test
    void aRuleGivenCategoryCountsWhenTheOwnerChoseNone() {
        budgets.set(groceries, 40000, "EUR");
        categories.addRule(new CategoryService.RuleInput("Corner Grocery", null, null, null, null, null, groceries));
        deliver(everyday, "2026-11-04", -4321, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        categories.categoriseNew();

        assertThat(spent(groceries, "2026-11")).isEqualTo(4321);
    }

    @Test
    void aRowWithoutACategoryCountsInNoBudget() {
        budgets.set(groceries, 40000, "EUR");
        deliver(everyday, "2026-11-04", -4321, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");

        assertThat(spent(groceries, "2026-11")).isZero();
    }

    @Test
    void anIncomingRowInTheCategoryLowersWhatWasSpentAndMayTakeItBelowZero() {
        budgets.set(groceries, 40000, "EUR");
        book(everyday, "2026-11-03", -5000, groceries);
        book(everyday, "2026-11-05", 1234, groceries);

        assertThat(spent(groceries, "2026-11")).isEqualTo(3766);

        book(everyday, "2026-11-06", 9999, groceries);
        assertThat(spent(groceries, "2026-11")).as("shown as it is").isEqualTo(-6233);
        assertThat(row(groceries, "2026-11").progress().over()).isFalse();
    }

    @Test
    void aTransferAPendingRowAndAPrivateExpenseTheSourceNoLongerReportsAddNothing() {
        budgets.set(groceries, 40000, "EUR");
        // A transfer between the two private accounts, with a category chosen before it was recognised.
        long out = deliver(everyday, "2026-11-04", -10000, TransactionStatus.BOOKED, "Sam Voorbeeld", SAVINGS_IBAN);
        long in = deliver(savings, "2026-11-04", 10000, TransactionStatus.BOOKED, "Sam Voorbeeld", "NL51XMPL0000000001");
        categories.setHand(out, groceries);
        transfers.recognise();
        assertThat(jdbc.sql("select is_transfer from transactions where id in (?, ?)").params(out, in).query(Integer.class).list()).containsOnly(1);
        // A pending row.
        long pending = deliver(everyday, "2026-11-05", -2500, TransactionStatus.PENDING, "Corner Grocery", "NL10SHOP0000000101");
        categories.setHand(pending, groceries);
        // A private expense the source no longer reports.
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345), expense("e2", "2026-11-07", 1000)),
                LocalDate.of(2026, 11, 1), Removal.GUARDED);
        categories.setHand(storedId(bookkeeping, "e1"), groceries);
        categories.setHand(storedId(bookkeeping, "e2"), groceries);
        assertThat(spent(groceries, "2026-11")).isEqualTo(3345);
        BookkeepingDeliveryReport report = transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345)),
                LocalDate.of(2026, 11, 1), Removal.GUARDED);
        assertThat(report.removed()).isEqualTo(1);

        assertThat(spent(groceries, "2026-11")).as("neither the transfer, nor the pending row, nor the removed expense").isEqualTo(2345);
    }

    @Test
    void aPrivateExpenseFromTheBookkeepingSourceAddsAndItsRefundLowersIt() {
        budgets.set(groceries, 40000, "EUR");
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345)), LocalDate.of(2026, 11, 1), Removal.GUARDED);
        categories.setHand(storedId(bookkeeping, "e1"), groceries);
        assertThat(spent(groceries, "2026-11")).isEqualTo(2345);

        // The refund is stored positive (issue #117).
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-06", 2345),
                new DeliveredTransaction(LocalDate.of(2026, 11, 8), null, 500, "EUR", "Corner Grocery", null, "Refund", TransactionStatus.BOOKED, "r1",
                        "raw r1")), LocalDate.of(2026, 11, 1), Removal.GUARDED);
        categories.setHand(storedId(bookkeeping, "r1"), groceries);

        assertThat(spent(groceries, "2026-11")).isEqualTo(1845);
    }

    @Test
    void theLastDayOfThePreviousMonthAndTheFirstDayOfTheNextDoNotCount() {
        budgets.set(groceries, 40000, "EUR");
        book(everyday, "2026-10-31", -1000, groceries);
        book(everyday, "2026-11-01", -2000, groceries);
        book(everyday, "2026-11-30", -4000, groceries);
        book(everyday, "2026-12-01", -8000, groceries);
        clock.set("2026-12-02");

        assertThat(spent(groceries, "2026-11")).isEqualTo(6000);
    }

    @Test
    void anArchivedPrivateAccountStillCountsForTheMonthsItHasRowsIn() {
        budgets.set(groceries, 40000, "EUR");
        book(savings, "2026-11-03", -3000, groceries);
        accounts.archive(savings.id());

        assertThat(spent(groceries, "2026-11")).isEqualTo(3000);
    }

    // ----- the month seen on the 10th, the 25th and after it ends

    @Test
    void theSameMonthSeenOnThe10thThe25thAndAfterItEnds() {
        clock.set("2026-11-01");
        budgets.set(groceries, 40000, "EUR");
        book(everyday, "2026-11-08", -10000, groceries);
        clock.set("2026-11-10");
        BudgetProgress tenth = row(groceries, "2026-11").progress();
        assertThat(tenth.leftCents()).isEqualTo(30000);
        assertThat(tenth.pace()).as("100.00 is at or below 400.00 x 10 / 30").isEqualTo(Pace.ON_TRACK);
        assertThat(tenth.near()).isFalse();
        assertThat(budgets.month(month("2026-11")).attention()).isEmpty();

        book(everyday, "2026-11-20", -28000, groceries);
        clock.set("2026-11-25");
        BudgetProgress twentyFifth = row(groceries, "2026-11").progress();
        assertThat(twentyFifth.spentCents()).isEqualTo(38000);
        assertThat(twentyFifth.percent()).isEqualTo(95);
        assertThat(twentyFifth.near()).isTrue();
        assertThat(budgets.month(month("2026-11")).attention()).extracting(r -> r.category().id()).containsExactly(groceries);

        clock.set("2026-12-02");
        BudgetProgress ended = row(groceries, "2026-11").progress();
        assertThat(ended.spentCents()).isEqualTo(38000);
        assertThat(ended.limitCents()).isEqualTo(40000);
        assertThat(ended.pace()).as("a past month has no pace").isEqualTo(Pace.NONE);
        assertThat(budgets.month(month("2026-12")).attention()).as("nothing is carried into the next month").isEmpty();
        assertThat(spent(groceries, "2026-12")).isZero();
    }

    @Test
    void theNearPercentOfTheServiceDecidesWhatTheOverviewLists() {
        budgets.set(groceries, 40000, "EUR");
        book(everyday, "2026-11-03", -32000, groceries);
        assertThat(budgets.month(month("2026-11")).attention()).hasSize(1);

        BudgetService strict = new BudgetService(jdbc, clock, manager, accounts, transactions, 90);
        assertThat(strict.month(month("2026-11")).attention()).as("320.00 of 400.00 is not near at 90 percent").isEmpty();
    }

    // ----- merge, archive and delete

    @Test
    void mergingCombinesTheLimitsMonthByMonthAndRemovesTheMergedRows() {
        clock.set("2026-09-02");
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-10-02");
        budgets.set(shopping, 10000, "EUR");
        clock.set("2026-11-02");
        budgets.set(groceries, 30000, "EUR");
        book(everyday, "2026-10-10", -15000, groceries);
        book(everyday, "2026-10-12", -4000, shopping);

        categories.merge(shopping, groceries);

        assertThat(row(groceries, "2026-09").limitCents()).isEqualTo(40000);
        assertThat(row(groceries, "2026-10").limitCents()).isEqualTo(50000);
        assertThat(row(groceries, "2026-11").limitCents()).isEqualTo(40000);
        assertThat(spent(groceries, "2026-10")).as("past months stay readable: combined spending against the combined limit").isEqualTo(19000);
        assertThat(budgets.steps(shopping)).as("Shopping's rows are gone").isEmpty();
        assertThat(jdbc.sql("select count(*) from budget where category_id = ?").param(shopping).query(Long.class).single()).isZero();
    }

    @Test
    void mergingACategoryWithoutABudgetChangesNothingAndOneIntoAnUnbudgetedTargetMovesTheLimits() {
        clock.set("2026-10-02");
        budgets.set(groceries, 40000, "EUR");
        long other = categories.add("Pets", Scope.PRIVATE).id();
        categories.merge(other, groceries);
        assertThat(budgets.steps(groceries)).containsExactly(new Step(month("2026-10"), 40000L));

        long snacks = categories.add("Snacks", Scope.PRIVATE).id();
        categories.merge(groceries, snacks);
        assertThat(budgets.steps(snacks)).containsExactly(new Step(month("2026-10"), 40000L));
        assertThat(budgets.steps(groceries)).isEmpty();
    }

    @Test
    void aMergeThatFailsLeavesTheBudgetRowsAsTheyWere() {
        clock.set("2026-10-02");
        budgets.set(groceries, 40000, "EUR");
        budgets.set(shopping, 10000, "EUR");
        long before = rows();

        assertThatThrownBy(() -> categories.merge(shopping, businessCosts)).isInstanceOf(CategoryException.class);
        assertThatThrownBy(() -> categories.merge(shopping, shopping)).isInstanceOf(CategoryException.class);

        assertThat(rows()).isEqualTo(before);
    }

    @Test
    void archivingIsRefusedWhileALimitAppliesAndAllowedOnceItIsRemovedAndPastMonthsStayReadable() {
        clock.set("2026-10-02");
        budgets.set(groceries, 40000, "EUR");
        book(everyday, "2026-10-10", -15000, groceries);
        // A rule that sets it would refuse first, so none is made here.
        assertThatThrownBy(() -> categories.archive(groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.BUDGET_CURRENT));
        assertThat(categories.category(groceries).archived()).isFalse();

        clock.set("2026-11-02");
        budgets.remove(groceries);
        categories.archive(groceries);

        assertThat(categories.category(groceries).archived()).isTrue();
        BudgetRow past = row(groceries, "2026-10");
        assertThat(past.category().archived()).as("marked archived").isTrue();
        assertThat(past.spentCents()).isEqualTo(15000);
        assertThat(past.limitCents()).isEqualTo(40000);
        assertThat(budgets.month(month("2026-11")).available()).extracting(Category::id).doesNotContain(groceries);
    }

    @Test
    void aCategoryWithABudgetRowCannotBeDeletedEvenWhenTheBudgetWasRemoved() {
        long pets = categories.add("Pets", Scope.PRIVATE).id();
        budgets.set(pets, 5000, "EUR");
        assertThatThrownBy(() -> categories.delete(pets)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.BUDGET_HISTORY));

        clock.set("2026-12-01");
        budgets.remove(pets);
        assertThatThrownBy(() -> categories.delete(pets)).isInstanceOf(CategoryException.class);
        assertThat(categories.budgetRows(pets)).isEqualTo(2);
        assertThat(categories.category(pets).name()).isEqualTo("Pets");
    }

    @Test
    void aCategoryWithoutABudgetCanStillBeDeleted() {
        long pets = categories.add("Pets", Scope.PRIVATE).id();
        categories.delete(pets);
        assertThat(categories.categories()).extracting(Category::id).doesNotContain(pets);
    }

    // ----- what the owner entered is never lost

    @Test
    void aDeliveryAndABookkeepingFetchLeaveTheBudgetsAsTheyWere() {
        budgets.set(groceries, 40000, "EUR");
        clock.set("2026-12-01");
        budgets.remove(groceries);
        String before = jdbc.sql("select * from budget order by 1, 2").query().listOfRows().toString();

        book(everyday, "2026-12-02", -1234, groceries);
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-12-03", 2345)), LocalDate.of(2026, 12, 1), Removal.GUARDED);

        assertThat(jdbc.sql("select * from budget order by 1, 2").query().listOfRows().toString()).isEqualTo(before);
    }

    // ----- what the figures rest on

    @Test
    void theAgeCoversThePrivateAccountsInUseAndTheBookkeepingAccountWhenThereIsOne() {
        assertThat(budgets.basis().orElseThrow().accountIds()).as("two manual accounts without a transaction cannot deliver (issue #703)").isEmpty();

        deliver(everyday, "2026-11-01", -100, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        Account bookkeeping = accounts.ensureBookkeepingAccount();

        assertThat(budgets.basis().orElseThrow().accountIds()).containsExactlyInAnyOrder(everyday.id(), bookkeeping.id());
        assertThat(budgets.basis().orElseThrow().oldestDelivery()).as("the bookkeeping account never had a delivery").isEmpty();
    }

    @Test
    void aBankLinkedAccountCountsEvenWithoutATransactionSoARealGapShows() {
        accounts.attachToBank(savings.id());

        FixedCostBasis basis = budgets.basis().orElseThrow();

        assertThat(basis.accountIds()).containsExactly(savings.id());
        assertThat(basis.oldestDelivery()).as("No transactions delivered yet").isEmpty();
    }

    @Test
    void aManualAccountWithOnlyTypedBalancesDoesNotCountNextToADeliveredOne() {
        clock.set("2026-11-01");
        deliver(everyday, "2026-11-01", -100, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");

        FixedCostBasis basis = budgets.basis().orElseThrow();

        assertThat(basis.accountIds()).containsExactly(everyday.id());
        assertThat(basis.oldestDelivery()).hasValue(Instant.parse("2026-11-01T12:00:00Z"));
    }

    @Test
    void theOldestDeliveryIsTheLeastCurrentOne() {
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        clock.set("2026-11-01");
        deliver(everyday, "2026-11-01", -100, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        clock.set("2026-11-05");
        deliver(savings, "2026-11-05", -100, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000101");
        clock.set("2026-11-08");
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("e1", "2026-11-08", 100)), LocalDate.of(2026, 11, 1), Removal.GUARDED);

        assertThat(budgets.basis().orElseThrow().oldestDelivery()).hasValue(Instant.parse("2026-11-01T12:00:00Z"));
    }

    @Test
    void withoutAPrivateAccountThereIsNothingToDateTheFiguresBy() {
        jdbc.sql("delete from account").update();
        assertThat(budgets.basis()).isEmpty();
    }

    // ----- logging

    @Test
    void noCategoryNameOrAmountIsWrittenToTheLog() {
        LogCapture log = LogCapture.open();
        try (log) {
            long secret = categories.add("SecretBudgetCategory", Scope.PRIVATE).id();
            budgets.set(secret, 123456, "EUR");
            book(everyday, "2026-11-03", -98765, secret);
            budgets.month(month("2026-11"));
            budgets.remove(secret);
            assertThatThrownBy(() -> budgets.set(secret, 0, "EUR")).isInstanceOf(BudgetException.class);
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("SecretBudgetCategory", "1234.56", "123456", "987.65", "98765");
    }

    @Test
    void aRefusalNamesItsReasonOnlyNeverTheCategoryOrTheAmount() {
        long secret = categories.add("SecretBudgetCategory", Scope.PRIVATE).id();
        assertThatThrownBy(() -> budgets.set(secret, -98765, "EUR")).hasMessage("refused: LIMIT_NEGATIVE");
    }

    // ----- helpers

    private static DeliveredTransaction expense(String id, String day, long spentCents) {
        return new DeliveredTransaction(LocalDate.parse(day), null, Math.negateExact(spentCents), "EUR", "Corner Grocery", null, "Private expense",
                TransactionStatus.BOOKED, id, "{\"id\":\"" + id + "\"}");
    }

    private long storedId(Account account, String reference) {
        return jdbc.sql("select id from transactions where account_id = ? and reference = ?").params(account.id(), reference).query(Long.class).single();
    }

    // ----- issue #422: a transfer between own accounts is not committed

    /** A monthly private fixed cost of 25.00 in {@code groceries} (the budget under test) that pays {@code iban}, from no account. */
    private FixedCost payingTo(String iban, String name) {
        return fixedCosts.create("Monthly saving", Scope.PRIVATE, Money.parse("25.00"), Rhythm.MONTHLY, LocalDate.parse("2026-10-20"), name, iban,
                null, groceries);
    }

    private void listOwnIban(String iban) {
        jdbc.sql("insert into own_iban (iban, name, scope, created_at) values (?, 'Old savings', 'private', '2026-03-12T10:00:00Z')")
                .param(iban).update();
    }

    @Test
    void aFixedCostThatPaysAnOwnAccountIsNotCommittedAndTheBudgetKeepsItsLeft() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        payingTo(SAVINGS_IBAN, "Own savings");

        BudgetRow row = row(groceries, "2026-10");

        assertThat(row.committedCents()).isZero();
        assertThat(row.committed()).isEmpty();
        assertThat(row.progress().leftCents()).isEqualTo(10000);
    }

    @Test
    void anIbanThatIsOnlyOnTheOwnListAnArchivedAccountOrABusinessAccountIsAlsoATransfer() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");

        payingTo("NL67XMPL0000000004", "Old savings");
        assertThat(committed(groceries, "2026-10")).as("not yet known as own").isEqualTo(2500);
        listOwnIban("NL67XMPL0000000004");
        assertThat(committed(groceries, "2026-10")).as("own-IBAN entry").isZero();

        Account closed = accounts.addManual("Closed", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000009");
        payingTo("NL24XMPL0000000009", "Closed savings");
        assertThat(committed(groceries, "2026-10")).as("account that is still open").isZero();
        accounts.archive(closed.id());
        assertThat(committed(groceries, "2026-10")).as("archived account").isZero();

        jdbc.sql("delete from fixed_cost").update();
        payingTo("NL94XMPL0000000003", "Company");
        assertThat(committed(groceries, "2026-10")).as("business account").isZero();
    }

    @Test
    void theIbanIsComparedCompactAndUpperCaseOnBothSides() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");

        payingTo("nl24 xmpl 0000 0000 02", "Own savings");
        assertThat(committed(groceries, "2026-10")).as("spaces and lower case in the fixed cost").isZero();

        jdbc.sql("delete from fixed_cost").update();
        jdbc.sql("update account set iban = 'nl24 xmpl 0000 0000 02' where id = ?").param(savings.id()).update();
        payingTo("NL24XMPL0000000002", "Own savings");
        assertThat(committed(groceries, "2026-10")).as("spaces and lower case in the account").isZero();
    }

    @Test
    void anOrdinaryCounterpartyANameOnlyAndTheOwnAccountOfTheFixedCostStayCommitted() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");

        payingTo("NL10SHOP0000000101", "Example Landlord");
        assertThat(committed(groceries, "2026-10")).as("another party").isEqualTo(2500);

        fixedCosts.create("Name only", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, LocalDate.parse("2026-10-21"), "Own savings", null, null,
                groceries);
        assertThat(committed(groceries, "2026-10")).as("a name says nothing").isEqualTo(3500);

        fixedCosts.create("Leaves from its own account", Scope.PRIVATE, Money.parse("5.00"), Rhythm.MONTHLY, LocalDate.parse("2026-10-22"),
                "Own account", "NL51XMPL0000000001", everyday.id(), groceries);
        assertThat(committed(groceries, "2026-10")).as("the IBAN of its own account is no move between accounts").isEqualTo(4000);
    }

    @Test
    void aFixedCostMarkedAsATransferByHandIsNotCommittedAndUnmarkingItCommitsItAgain() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        FixedCost cost = payingTo(null, "Example Landlord");
        assertThat(committed(groceries, "2026-10")).as("not marked").isEqualTo(2500);

        fixedCosts.update(cost.id(), cost.name(), Scope.PRIVATE, cost.amount(), cost.rhythm(), cost.firstDue(), "Example Landlord", null, null,
                groceries, true);
        assertThat(committed(groceries, "2026-10")).as("marked").isZero();
        assertThat(row(groceries, "2026-10").progress().leftCents()).isEqualTo(10000);

        fixedCosts.update(cost.id(), cost.name(), Scope.PRIVATE, cost.amount(), cost.rhythm(), cost.firstDue(), "Example Landlord", null, null,
                groceries, false);
        assertThat(committed(groceries, "2026-10")).as("unmarked").isEqualTo(2500);
        assertThat(fixedCosts.get(cost.id()).categoryId()).as("the owner's category stays").isEqualTo(groceries);
    }

    @Test
    void addingAndRemovingAnOwnIbanChangesTheFigureOnTheNextReadWithNothingStored() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        payingTo("NL67XMPL0000000004", "Old savings");
        assertThat(committed(groceries, "2026-10")).isEqualTo(2500);

        listOwnIban("NL67XMPL0000000004");
        assertThat(committed(groceries, "2026-10")).isZero();

        jdbc.sql("delete from own_iban").update();
        assertThat(committed(groceries, "2026-10")).isEqualTo(2500);
        assertThat(fixedCosts.get(fixedCosts.months(Scope.PRIVATE).get(0).cost().id()).categoryId()).as("the owner's category stays").isEqualTo(groceries);
    }

    // ----- issue #194: fixed costs still to come are committed in their category's budget

    /** A monthly fixed cost of the private scope called Example Telecom, in {@code category}, first charged on {@code firstDue}. */
    private FixedCost telecom(long category, String firstDue, String amount) {
        return fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse(amount), Rhythm.MONTHLY, LocalDate.parse(firstDue),
                "Example Telecom", "NL53SHOP0000000103", null, category);
    }

    private long committed(long category, String month) {
        return row(category, month).committedCents();
    }

    @Test
    void aPrivateFixedCostStillToComeInABudgetedCategoryIsCommittedAndLowersWhatIsLeft() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        telecom(groceries, "2026-10-20", "25.00");

        BudgetRow row = row(groceries, "2026-10");

        assertThat(row.committedCents()).isEqualTo(2500);
        assertThat(row.spentCents()).isZero();
        assertThat(row.progress().leftCents()).isEqualTo(7500);
        assertThat(row.committed()).extracting(m -> m.cost().name()).containsExactly("Example Telecom");
    }

    @Test
    void oncePaidSkippedPausedOrEndedAFixedCostCommitsNothing() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        FixedCost ticked = telecom(groceries, "2026-10-20", "25.00");
        assertThat(committed(groceries, "2026-10")).isEqualTo(2500);

        fixedCosts.tick(ticked.id());
        assertThat(committed(groceries, "2026-10")).as("ticked").isZero();
        fixedCosts.untick(ticked.id());
        assertThat(committed(groceries, "2026-10")).as("unticked again").isEqualTo(2500);

        fixedCosts.skip(ticked.id(), month("2026-10"));
        assertThat(committed(groceries, "2026-10")).as("skipped").isZero();

        FixedCost paused = telecom(groceries, "2026-10-21", "10.00");
        fixedCosts.pause(paused.id());
        assertThat(row(groceries, "2026-10").committed()).as("paused: not counted").extracting(m -> m.cost().id()).doesNotContain(paused.id());

        FixedCost ended = telecom(groceries, "2026-10-22", "10.00");
        clock.set("2026-10-23");
        fixedCosts.end(ended.id(), LocalDate.parse("2026-10-22"));
        clock.set("2026-10-25");
        assertThat(row(groceries, "2026-10").committed()).as("ended: not counted").extracting(m -> m.cost().id()).doesNotContain(ended.id());
    }

    @Test
    void aFixedCostPaidByAMatchedTransactionCommitsNothingAndAnUntickedMatchCommitsAgain() {
        clock.set("2026-10-25");
        budgets.set(groceries, 10000, "EUR");
        FixedCost cost = telecom(groceries, "2026-10-20", "25.00");
        assertThat(committed(groceries, "2026-10")).as("overdue still counts").isEqualTo(2500);

        deliver(everyday, "2026-10-21", -2500, TransactionStatus.BOOKED, "Example Telecom", "NL53SHOP0000000103");
        fixedCosts.matchPayments();
        assertThat(committed(groceries, "2026-10")).as("matched: its transaction is spent, not committed").isZero();

        fixedCosts.untick(cost.id());
        assertThat(committed(groceries, "2026-10")).as("a match the owner reversed commits again").isEqualTo(2500);
    }

    @Test
    void aChargeThatArrivedWithoutBeingMatchedIsSpentAndNotAlsoCommitted() {
        clock.set("2026-10-25");
        budgets.set(groceries, 5000, "EUR");
        FixedCost cost = telecom(groceries, "2026-10-20", "25.00");
        assertThat(row(groceries, "2026-10").progress().leftCents()).as("overdue, not yet booked: committed").isEqualTo(2500);

        long charge = deliver(everyday, "2026-10-21", -3000, TransactionStatus.BOOKED, "Example Telecom", "NL53SHOP0000000103");
        categories.setHand(charge, groceries);

        BudgetRow row = row(groceries, "2026-10");
        assertThat(row.spentCents()).isEqualTo(3000);
        assertThat(row.committedCents()).as("the charge has arrived: not committed again (issue #384)").isZero();
        assertThat(row.progress().leftCents()).isEqualTo(2000);
        assertThat(fixedCosts.links()).isEmpty();

        fixedCosts.untick(cost.id());
        assertThat(committed(groceries, "2026-10")).as("the owner's untick commits it again").isEqualTo(2500);
    }

    @Test
    void aBusinessFixedCostAndOneInAnUnbudgetedCategoryCommitNothing() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        fixedCosts.create("Example Insurance", Scope.BUSINESS, Money.parse("40.00"), Rhythm.MONTHLY, LocalDate.parse("2026-10-20"), null, null, null,
                businessCosts);
        telecom(shopping, "2026-10-20", "25.00");

        assertThat(committed(groceries, "2026-10")).isZero();
        assertThat(budgeted(shopping, "2026-10")).isFalse();
    }

    @Test
    void aFixedCostChargedInAnotherMonthOfItsRhythmCommitsNothingThisMonth() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        fixedCosts.create("Example Insurance", Scope.PRIVATE, Money.parse("90.00"), Rhythm.YEARLY, LocalDate.parse("2026-11-20"), null, null, null,
                groceries);

        assertThat(committed(groceries, "2026-10")).isZero();
    }

    @Test
    void twoFixedCostsOfOneCategoryAddUp() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        telecom(groceries, "2026-10-20", "25.00");
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.parse("12.34"), Rhythm.MONTHLY, LocalDate.parse("2026-10-10"), null, null, null,
                groceries);

        BudgetRow row = row(groceries, "2026-10");

        assertThat(row.committedCents()).isEqualTo(3734);
        assertThat(row.committed()).extracting(m -> m.cost().name()).containsExactly("Example Gym", "Example Telecom");
    }

    @Test
    void aPastMonthShowsNothingCommitted() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        telecom(groceries, "2026-10-20", "25.00");
        clock.set("2026-11-05");

        assertThat(committed(groceries, "2026-10")).isZero();
        assertThat(row(groceries, "2026-10").committed()).isEmpty();
        assertThat(committed(groceries, "2026-11")).as("this month it is still to come again").isEqualTo(2500);
    }

    @Test
    void theOverviewListsABudgetWhoseSpentPlusCommittedIsNearEvenWhenSpentAloneIsNot() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        book(everyday, "2026-10-03", -5000, groceries);
        assertThat(budgets.month(month("2026-10")).attention()).isEmpty();

        telecom(groceries, "2026-10-20", "35.00");

        BudgetMonth month = budgets.month(month("2026-10"));
        assertThat(month.attention()).hasSize(1);
        assertThat(month.attention().get(0).progress().near()).isTrue();
        assertThat(month.attention().get(0).progress().percent()).as("the percent stays on what was spent").isEqualTo(50);
    }

    @Test
    void whatIsCommittedRestsOnTheAccountTheFixedCostLeavesFromEvenWhenItWasArchivedSince() {
        clock.set("2026-10-05");
        budgets.set(groceries, 10000, "EUR");
        Account old = accounts.addManual("Old account", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("25.00"), Rhythm.MONTHLY, LocalDate.parse("2026-10-20"), null, null,
                old.id(), groceries);
        deliver(old, "2026-10-01", -100, TransactionStatus.BOOKED, "Example Telecom", "NL10SHOP0000000101"); // issue #703: it holds a transaction
        accounts.archive(old.id());

        assertThat(budgets.basis().orElseThrow().accountIds()).contains(old.id());
    }

    // ----- several first limits in one go

    @Test
    void severalLimitsStartTogetherAndOneThatIsThereAlreadyIsKept() {
        budgets.set(groceries, 40_000, "EUR");

        budgets.start(Map.of(groceries, 10_000L, shopping, 20_000L, eatingOut, 5_000L));

        assertThat(budgets.limitIn(groceries, month("2026-11"))).as("what the owner set stays").hasValue(40_000);
        assertThat(budgets.limitIn(shopping, month("2026-11"))).hasValue(20_000);
        assertThat(budgets.limitIn(eatingOut, month("2026-11"))).hasValue(5_000);
        assertThat(budgets.limitIn(shopping, month("2026-10"))).as("from this month on").isEmpty();
    }

    @Test
    void oneRefusedLimitStoresNoneOfThemAndNamesItsCategory() {
        Map<Long, Long> limits = new java.util.LinkedHashMap<>();
        limits.put(shopping, 20_000L);
        limits.put(eatingOut, 0L);

        assertThatThrownBy(() -> budgets.start(limits)).isInstanceOfSatisfying(BudgetService.StartRefused.class, refused -> {
            assertThat(refused.categoryId()).isEqualTo(eatingOut);
            assertThat(refused).cause().isInstanceOfSatisfying(BudgetException.class, e -> assertThat(e.reason()).isEqualTo(BudgetException.Reason.LIMIT_ZERO));
        });
        assertThat(budgets.storedBudgets()).isEmpty();
    }
}
