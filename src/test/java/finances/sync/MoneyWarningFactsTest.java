package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import finances.categories.BudgetService;
import finances.categories.SpendingService;
import finances.categories.Category;
import finances.money.Freshness;
import finances.money.Money;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The real facts of the money-warning notifications (issue #320), on a real, migrated SQLite file and the clock moved to 10 March 2027: a budget is
 * "passed" by exactly the rule the budgets page uses, and the figure and the forecast are the overview's, so a message and a page cannot disagree.
 * Fictional data only.
 */
class MoneyWarningFactsTest {

    @TempDir
    Path folder;

    BankHarness h;
    BudgetService budgets;
    HeadlineService headlines;
    ForecastService forecast;
    MoneyWarningFacts facts;
    MonthlyReviewService reviews;
    Account everyday;
    int references;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2027-03-10T12:00:00Z"));
        IncomeService income = new IncomeService(h.jdbc, h.clock, h.accounts, h.transactions);
        ReservationService reservations = new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions);
        budgets = new BudgetService(h.jdbc, h.clock, h.manager, h.accounts, h.transactions, 80);
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        AfterTaxClient client = new AfterTaxClient(new AfterTaxToken(h.dataFolder), "", Duration.ofSeconds(5));
        AfterTaxService afterTax = new AfterTaxService(client, new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
        headlines = new HeadlineService(h.accounts, freshness, afterTax, reservations);
        SpendingService spending = new SpendingService(h.jdbc, income);
        reviews = new MonthlyReviewService(income, spending, budgets, h.transactions, h.accounts, h.categories,
                new Bills(h.fixedCosts, reservations));
        forecast = new ForecastService(headlines, h.accounts, h.fixedCosts, income, reservations, budgets, spending, reviews, h.jdbc, "0");
        facts = new MoneyWarningFacts(budgets, headlines, forecast, freshness, reviews);
        everyday = h.accounts.addManual("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private void spend(Category category, long cents) {
        String reference = "ref-" + (++references);
        h.transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse("2027-03-05"), null, -cents, "EUR",
                "Corner Grocery", "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = h.jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        h.categories.setHand(id, category.id());
    }

    private Category budget(String name, long limitCents) {
        Category category = h.categories.add(name, Scope.PRIVATE);
        budgets.set(category.id(), limitCents, "EUR");
        return category;
    }

    @Test
    void aBudgetIsPassedOnlyWhenSpentIsOverTheLimitExactlyAtTheLimitIsNot() {
        Category pastime = budget("Pastime", 10000);
        Category garden = budget("Garden", 10000);
        spend(pastime, 10001);
        spend(garden, 10000);

        assertThat(facts.passedBudgets()).singleElement().satisfies(passed -> {
            assertThat(passed.categoryId()).isEqualTo(pastime.id());
            assertThat(passed.label()).isEqualTo("Pastime");
            assertThat(passed.overBy()).isEqualTo(Money.eur(1));
        });
        assertThat(facts.thisMonth()).isEqualTo(YearMonth.of(2027, 3));
    }

    /** Three payments of the category on the 1st, 2nd and 3rd of the month, together {@code cents} three times. */
    private void spendInMonth(Category category, YearMonth month, long cents) {
        for (int day = 1; day <= 3; day++) {
            String reference = "ref-" + (++references);
            h.transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(month.atDay(day), null, -cents, "EUR", "Corner Grocery", null,
                    "Fictional", TransactionStatus.BOOKED, reference, "raw " + reference)));
            h.categories.setHand(h.jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single(), category.id());
        }
    }

    @Test
    void aCategoryWellAboveItsUsualIsListedUnlessItHasABudget() {
        Category pastime = h.categories.add("Pastime", Scope.PRIVATE);
        Category garden = budget("Garden", 100_000);
        for (int back = 3; back >= 1; back--) {
            spendInMonth(pastime, YearMonth.of(2027, 3).minusMonths(back), 1_000);
            spendInMonth(garden, YearMonth.of(2027, 3).minusMonths(back), 1_000);
        }
        spendInMonth(pastime, YearMonth.of(2027, 3), 3_000);
        spendInMonth(garden, YearMonth.of(2027, 3), 3_000);

        assertThat(reviews.high()).hasSize(2);
        assertThat(facts.highSpending()).singleElement().satisfies(high -> {
            assertThat(high.categoryId()).isEqualTo(pastime.id());
            assertThat(high.label()).isEqualTo("Pastime");
            assertThat(high.spent()).isEqualTo(Money.eur(9_000));
            assertThat(high.usual()).isEqualTo(Money.eur(3_000));
        });
    }

    @Test
    void aBudgetIsNearAtTheOverviewsPercentAndBelowTheLimitNotWhenOverAndNotBelowThePercent() {
        Category exactly = budget("Exactly eighty", 10000);
        Category close = budget("Close", 10000);
        Category full = budget("Full", 10000);
        Category over = budget("Over", 10000);
        Category low = budget("Low", 10000);
        spend(exactly, 8000);
        spend(close, 9999);
        spend(full, 10000);
        spend(over, 10001);
        spend(low, 7999);

        assertThat(facts.nearBudgets()).extracting(MoneyWarningNotifier.NearBudget::label).containsExactlyInAnyOrder("Exactly eighty", "Close", "Full");
        assertThat(facts.nearBudgets()).filteredOn(near -> near.label().equals("Close")).singleElement().satisfies(near -> {
            assertThat(near.left()).isEqualTo(Money.eur(1));
            assertThat(near.limit()).isEqualTo(Money.eur(10000));
        });
        assertThat(facts.nearBudgets()).extracting(MoneyWarningNotifier.NearBudget::label).as("the budgets page's own near flag")
                .containsExactlyInAnyOrderElementsOf(budgets.month(budgets.thisMonth()).rows().stream().filter(row -> row.progress().near())
                        .map(row -> row.category().name()).toList());
    }

    @Test
    void aBudgetWithNoSpendingAndOneUnderItsLimitAreNotPassed() {
        budget("Pastime", 10000);
        Category garden = budget("Garden", 10000);
        spend(garden, 9999);

        assertThat(facts.passedBudgets()).isEmpty();
    }

    @Test
    void theFigureIsPrivateFreeToSpendAndHiddenWithoutABalance() {
        assertThat(facts.freeToSpend().shown()).isFalse();

        h.accounts.addBalance(everyday.id(), Money.eur(-2500), LocalDate.parse("2027-03-10"));

        MoneyWarningNotifier.Figure figure = facts.freeToSpend();
        assertThat(figure.shown()).isTrue();
        assertThat(figure.total()).isEqualTo(headlines.headlines().privateNumber().result().total()).isEqualTo(Money.eur(-2500));
    }

    @Test
    void businessAvailableIsHiddenWithoutAnAfterTaxSourceAndOtherwiseTheOverviewsBusinessNumber() {
        h.accounts.addBalance(everyday.id(), Money.eur(-2500), LocalDate.parse("2027-03-10"));

        MoneyWarningNotifier.Figure figure = facts.businessAvailable();

        assertThat(figure.shown()).as("no after-tax source in this setup, so there is no business number").isEqualTo(headlines.headlines().business().result().shown())
                .isFalse();
        assertThat(figure.total()).isNull();
    }

    @Test
    void businessAvailableIsTheAfterTaxAmountWithTheOverviewsStaleRule() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            AfterTaxService afterTax = new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(), Duration.ofSeconds(5)),
                    new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
            FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
            HeadlineService withSource = new HeadlineService(h.accounts, freshness, afterTax,
                    new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions));
            MoneyWarningFacts business = new MoneyWarningFacts(budgets, withSource, forecast, freshness, reviews);
            assertThat(business.businessAvailable().shown()).as("a source is set, but no value was fetched yet").isFalse();

            source.answer(FakeAfterTaxSource.available(h.clock.instant(), -4200));
            afterTax.test();

            MoneyWarningNotifier.Figure fresh = business.businessAvailable();
            assertThat(fresh.shown()).isTrue();
            assertThat(fresh.total()).isEqualTo(Money.eur(-4200)).isEqualTo(withSource.headlines().business().result().total());
            assertThat(fresh.stale()).isEqualTo(withSource.headlines().business().result().isStale()).isFalse();

            h.clock.set(Instant.parse("2027-04-20T12:00:00Z")); // far beyond the after-tax value's age limit
            MoneyWarningNotifier.Figure old = business.businessAvailable();
            assertThat(old.stale()).as("as the overview's card").isEqualTo(withSource.headlines().business().result().isStale()).isTrue();
        }
    }

    @Test
    void theForecastWarnsExactlyWhenTheOverviewDoesAndIsHiddenWithoutABalance() {
        assertThat(facts.forecast().shown()).isFalse();
        assertThat(facts.forecast().warns()).isFalse();

        h.accounts.addBalance(everyday.id(), Money.eur(-2500), LocalDate.parse("2027-03-10"));
        ForecastService.Estimate estimate = forecast.estimate();

        MoneyWarningNotifier.Forecast low = facts.forecast();
        assertThat(low.shown()).isTrue();
        assertThat(low.warns()).isEqualTo(forecast.warns(estimate)).isTrue();
        assertThat(low.lowest()).isEqualTo(estimate.result().lowest().amount());
        assertThat(low.on()).isEqualTo(estimate.result().lowest().date());

        h.accounts.addBalance(everyday.id(), Money.eur(500_000), LocalDate.parse("2027-03-10"));
        MoneyWarningNotifier.Forecast fine = facts.forecast();
        assertThat(fine.shown()).isTrue();
        assertThat(fine.warns()).isEqualTo(forecast.warns(forecast.estimate())).isFalse();
    }

    // ----- stale parts (issue #463): the pages' rule, not a second one

    @Test
    void aFigureWithAFreshBalanceIsNotStaleAndOneWithAnOldBalanceIsStaleOnTheOverviewAndInTheFacts() {
        h.accounts.addBalance(everyday.id(), Money.eur(-2500), LocalDate.parse("2027-03-10"));

        assertThat(headlines.headlines().privateNumber().result().isStale()).isFalse();
        assertThat(facts.freeToSpend().stale()).isFalse();
        assertThat(facts.forecast().stale()).isFalse();

        h.clock.set(Instant.parse("2027-06-10T12:00:00Z"));

        assertThat(headlines.headlines().privateNumber().result().isStale()).isTrue();
        assertThat(facts.freeToSpend().stale()).isTrue();
        assertThat(facts.forecast().stale()).isTrue();
    }

    @Test
    void aPassedBudgetIsStaleExactlyWhenTheAccountItRestsOnIsStale() {
        Category pastime = budget("Pastime", 10000);
        spend(pastime, 10001);
        h.accounts.addBalance(everyday.id(), Money.eur(500_000), LocalDate.parse("2027-03-10"));
        assertThat(facts.passedBudgets()).singleElement().satisfies(passed -> assertThat(passed.stale()).isFalse());

        h.clock.set(Instant.parse("2027-03-31T12:00:00Z")); // still March, the balance is 21 days old: past the 14 days of a current account

        assertThat(facts.passedBudgets()).singleElement().satisfies(passed -> assertThat(passed.stale()).isTrue());
    }
}
