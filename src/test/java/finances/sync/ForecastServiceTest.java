package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.Account;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCost;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.IncomeSource;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import finances.categories.BudgetService;
import finances.categories.SpendingService;
import finances.money.BuildUp;
import finances.money.Forecast;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.Rhythm;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which facts feed the forecast and on which day (issue #122), on a real, migrated SQLite file and the clock moved to a fixed day. The
 * day-by-day rules are {@code ForecastTest}. Fictional data only.
 */
class ForecastServiceTest {

    @TempDir
    Path folder;

    BankHarness h;
    IncomeService income;
    ReservationService reservations;
    BudgetService budgets;
    HeadlineService headlines;
    ForecastService forecast;
    Account everyday;
    int references;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        today("2027-03-10");
        income = new IncomeService(h.jdbc, h.clock, h.accounts, h.transactions);
        reservations = new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions);
        budgets = new BudgetService(h.jdbc, h.clock, h.manager, h.accounts, h.transactions, 80);
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        AfterTaxClient client = new AfterTaxClient(new AfterTaxToken(h.dataFolder), "", Duration.ofSeconds(5));
        AfterTaxService afterTax = new AfterTaxService(client, new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
        headlines = new HeadlineService(h.accounts, freshness, afterTax, reservations);
        forecast = forecastWith("0");
        everyday = account("Example Bank current", 100_000);
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private ForecastService forecastWith(String threshold) {
        SpendingService spending = new SpendingService(h.jdbc, income);
        MonthlyReviewService reviews = new MonthlyReviewService(income, spending, budgets, h.transactions, h.accounts, h.categories,
                new Bills(h.fixedCosts, reservations));
        return new ForecastService(headlines, h.accounts, h.fixedCosts, income, reservations, budgets, spending, reviews, h.jdbc, threshold);
    }

    private void today(String day) {
        h.clock.set(Instant.parse(day + "T12:00:00Z"));
    }

    private Account account(String name, long cents) {
        Account account = h.accounts.addManual(name, Scope.PRIVATE, Kind.CURRENT, null);
        h.accounts.addBalance(account.id(), Money.eur(cents), LocalDate.parse("2027-03-10"));
        return account;
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private static LocalDate day(String text) {
        return LocalDate.parse(text);
    }

    private IncomeSource allowance() {
        return income.create("Monthly allowance", IncomeKind.REPEATING, eur("1500.00"), Rhythm.MONTHLY, day("2027-01-25"), null, null, null);
    }

    private FixedCost fixed(String name, String amount, Rhythm rhythm, String firstDue) {
        return h.fixedCosts.create(name, Scope.PRIVATE, eur(amount), rhythm, day(firstDue), null, null, null);
    }

    /** The end-of-period balances as {@code date amount}, in order. */
    private List<String> points(ForecastService.Estimate estimate) {
        return estimate.result().periods().stream().map(p -> p.end() + " " + p.balance().format()).toList();
    }

    private ForecastService.Estimate estimate() {
        ForecastService.Estimate estimate = forecast.estimate();
        assertThat(estimate.shown()).as("a forecast is shown").isTrue();
        return estimate;
    }

    /** What is said of one day by one kind of event, as the periods list it. */
    private List<Forecast.Event> events(ForecastService.Estimate estimate, Forecast.Kind kind) {
        return estimate.result().periods().stream().flatMap(p -> p.events().stream()).filter(e -> e.kind() == kind).toList();
    }

    // ----- the hand-checked case

    @Test
    void aLowBalanceABigFixedCostAndAReservationGiveTheLowestPointInTheSecondMonth() {
        allowance();
        FixedCost landlord = fixed("Example Landlord", "1200.00", Rhythm.MONTHLY, "2027-01-01");
        h.fixedCosts.tick(landlord.id());
        fixed("Example Insurance", "900.00", Rhythm.YEARLY, "2026-04-15");
        reservations.create("Holiday", Scope.PRIVATE, eur("600.00"), day("2027-04-20"), false, Money.zero());

        ForecastService.Estimate estimate = estimate();

        assertThat(estimate.start().format()).isEqualTo("€1,000.00");
        assertThat(points(estimate)).containsExactly("2027-03-17 €1,000.00", "2027-03-24 €1,000.00", "2027-03-31 €2,500.00",
                "2027-04-30 €1,300.00", "2027-05-31 €1,600.00", "2027-06-30 €1,900.00");
        assertThat(estimate.result().lowest().amount().format()).isEqualTo("-€200.00");
        assertThat(estimate.result().lowest().date()).isEqualTo(day("2027-04-20"));
        assertThat(forecast.warns(estimate)).isTrue();
    }

    @Test
    void theForecastStoresNothingAndLeavesPrivateFreeToSpendAlone() {
        allowance();
        fixed("Example Insurance", "900.00", Rhythm.YEARLY, "2026-04-15");
        reservations.create("Holiday", Scope.PRIVATE, eur("600.00"), day("2027-04-20"), false, eur("300.00"));
        List<Integer> before = rowCounts();
        Money headline = headlines.headlines().privateNumber().result().total();

        forecast.estimate();
        forecast.estimate();

        assertThat(rowCounts()).isEqualTo(before);
        assertThat(headlines.headlines().privateNumber().result().total()).isEqualTo(headline);
        assertThat(headline.format()).as("the headline holds back the reservation, the forecast does not").isEqualTo("€700.00");
        assertThat(forecast.estimate().start().format()).isEqualTo("€1,000.00");
    }

    @Test
    void theThresholdTheOwnerSetWinsOverTheConfigurationAndClearingItGoesBack() {
        ForecastService configured = forecastWith("500");
        assertThat(configured.warnBelow().format()).isEqualTo("€500.00");
        assertThat(configured.stored()).isEmpty();

        h.jdbc.sql("update notification_settings set forecast_warn_below_cents = 25000 where id = 1").update();
        assertThat(configured.warnBelow().format()).as("read each time: a restore swaps the file").isEqualTo("€250.00");
        assertThat(configured.configured().format()).isEqualTo("€500.00");

        h.jdbc.sql("update notification_settings set forecast_warn_below_cents = 0 where id = 1").update();
        assertThat(configured.warnBelow().isZero()).as("zero set by the owner beats a configured 500").isTrue();
        h.jdbc.sql("update notification_settings set forecast_warn_below_cents = null where id = 1").update();
        assertThat(configured.warnBelow().format()).isEqualTo("€500.00");
    }

    @Test
    void aPausedIncomeSourceAddsNoIncomeUntilItIsResumed() {
        IncomeSource source = allowance();
        assertThat(events(estimate(), Forecast.Kind.INCOME)).as("a running source is expected").isNotEmpty();

        income.pause(source.id());
        assertThat(events(estimate(), Forecast.Kind.INCOME)).isEmpty();

        income.resume(source.id());
        assertThat(events(estimate(), Forecast.Kind.INCOME)).isNotEmpty();
    }

    @Test
    void freeToSpendOnTheFirstDayIsTheHeadlineAndAReservationStopsHoldingWhenItIsDue() {
        reservations.create("Holiday", Scope.PRIVATE, eur("600.00"), day("2027-04-20"), false, eur("300.00"));
        reservations.create("Business tax", Scope.BUSINESS, eur("700.00"), day("2027-04-21"), false, Money.zero());

        ForecastService.Estimate estimate = estimate();
        Forecast.Result result = estimate.result();

        assertThat(result.freeDays().getFirst().amount()).as("the headline holds back the reservation").isEqualTo(estimate.number().result().total());
        assertThat(result.freeDays().getFirst().amount().format()).isEqualTo("€700.00");
        assertThat(result.freeDays().getFirst().amount().format()).isNotEqualTo(result.days().getFirst().amount().format());
        assertThat(result.freeLowest().date()).as("paying it is the lowest point: it stops holding and the money is gone").isEqualTo(day("2027-04-20"));
        assertThat(result.freeLowest().amount().format()).isEqualTo("€400.00");
        assertThat(result.freeDays().getLast().amount()).as("the business reservation never holds a private balance")
                .isEqualTo(result.days().getLast().amount());
    }

    private List<Integer> rowCounts() {
        List<String> tables = h.jdbc.sql("select name from sqlite_master where type = 'table' and name not like 'sqlite_%' order by name")
                .query(String.class).list();
        return tables.stream().map(t -> h.count("select count(*) from \"" + t + "\"")).toList();
    }

    // ----- when the points fall

    @Test
    void theWeeklyPointsStopAtTheEndOfTheMonthAndThreeMonthEndsFollow() {
        ForecastService.Estimate estimate = estimate();

        assertThat(points(estimate)).extracting(p -> p.substring(0, 10)).containsExactly("2027-03-17", "2027-03-24", "2027-03-31", "2027-04-30",
                "2027-05-31", "2027-06-30");
    }

    @Test
    void onTheLastDayOfTheMonthThisMonthHasOnePointAndItIsToday() {
        today("2027-03-31");
        ForecastService.Estimate estimate = estimate();

        assertThat(points(estimate)).extracting(p -> p.substring(0, 10)).containsExactly("2027-03-31", "2027-04-30", "2027-05-31", "2027-06-30");
        assertThat(ForecastService.periodEnds(day("2027-03-24"))).containsExactly(day("2027-03-31"), day("2027-04-30"), day("2027-05-31"),
                day("2027-06-30"));
    }

    // ----- income

    @Test
    void incomeDueTodayCountsTodayAndIncomeThatIsLateCountsTodayToo() {
        today("2027-03-25");
        allowance();
        income.create("Late subsidy", IncomeKind.REPEATING, eur("200.00"), Rhythm.MONTHLY, day("2027-03-20"), null, null, null);

        List<Forecast.Event> events = events(estimate(), Forecast.Kind.INCOME);

        assertThat(events).filteredOn(e -> e.label().equals("Monthly allowance")).first().satisfies(e -> {
            assertThat(e.date()).isEqualTo(day("2027-03-25"));
            assertThat(e.late()).as("due today is not late").isFalse();
        });
        assertThat(events).filteredOn(e -> e.label().equals("Late subsidy")).first().satisfies(e -> {
            assertThat(e.date()).isEqualTo(day("2027-03-25"));
            assertThat(e.late()).isTrue();
        });
    }

    @Test
    void aRepeatingIncomePartlyReceivedCountsTheRestAndOneReceivedInFullCountsNothing() {
        IncomeSource source = allowance();
        income.create("Example Client BV", IncomeKind.REPEATING, eur("300.00"), Rhythm.MONTHLY, day("2027-01-05"), null, null, null);
        long part = book(everyday, "2027-03-08", 60_000);
        income.link(part, source.id(), YearMonth.of(2027, 3));
        IncomeSource client = income.sources().stream().filter(s -> s.name().equals("Example Client BV")).findFirst().orElseThrow();
        income.link(book(everyday, "2027-03-05", 30_000), client.id(), YearMonth.of(2027, 3));

        List<Forecast.Event> events = events(estimate(), Forecast.Kind.INCOME);

        assertThat(events).filteredOn(e -> e.label().equals("Monthly allowance") && e.date().getMonthValue() == 3).singleElement()
                .satisfies(e -> assertThat(e.amount().format()).isEqualTo("€900.00"));
        assertThat(events).filteredOn(e -> e.label().equals("Example Client BV") && e.date().getMonthValue() == 3)
                .as("received in full: nothing more is expected this month").isEmpty();
        assertThat(events).filteredOn(e -> e.label().equals("Example Client BV") && e.date().getMonthValue() == 4).hasSize(1);
    }

    @Test
    void anIrregularSourceCountsItsExpectedAmountOnTheLastDayOfTheMonthAndNothingWithoutOne() {
        IncomeSource bonus = income.create("Yearly bonus", IncomeKind.IRREGULAR, null, null, null, null, null, null);
        income.setExpected(bonus.id(), YearMonth.of(2027, 5), eur("2000.00"));

        List<Forecast.Event> events = events(estimate(), Forecast.Kind.INCOME);

        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.date()).isEqualTo(day("2027-05-31"));
            assertThat(e.amount().format()).isEqualTo("€2,000.00");
        });
    }

    @Test
    void theBuiltInSourceOfThePrivateExpensesIsForecastLikeAnyIrregularSourceMinusWhatWasReceived() {
        income.ensureBusinessPaidSource();
        IncomeSource paid = income.sources().stream().filter(IncomeSource::builtIn).findFirst().orElseThrow();
        income.setExpected(paid.id(), YearMonth.of(2027, 3), eur("200.00"));
        income.setExpected(paid.id(), YearMonth.of(2027, 5), eur("200.00"));
        Account bookkeeping = h.accounts.ensureBookkeepingAccount();
        h.transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(day("2027-03-05"), null, -1_234, "EUR", "Corner Grocery",
                null, "Fictional purchase", TransactionStatus.BOOKED, "exp-1", "raw")), day("2027-03-01"), finances.accounts.Removal.GUARDED);

        List<Forecast.Event> events = events(estimate(), Forecast.Kind.INCOME);

        assertThat(events).extracting(Forecast.Event::date, e -> e.amount().format())
                .containsExactly(org.assertj.core.api.Assertions.tuple(day("2027-03-31"), "€187.66"),
                        org.assertj.core.api.Assertions.tuple(day("2027-05-31"), "€200.00"));
    }

    @Test
    void incomeThatNoSourceClaimsCountsForNothing() {
        book(everyday, "2027-03-08", 123_400);

        assertThat(events(estimate(), Forecast.Kind.INCOME)).isEmpty();
    }

    // ----- fixed costs and reservations

    @Test
    void anOverdueUnpaidFixedCostAndAnOverdueOpenReservationCountToday() {
        today("2027-03-02");
        fixed("Example Gym", "30.00", Rhythm.MONTHLY, "2027-02-01");
        reservations.create("Holiday", Scope.PRIVATE, eur("600.00"), day("2027-03-20"), false, Money.zero());
        today("2027-03-25");

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.FIXED_COST).getFirst()).satisfies(e -> {
            assertThat(e.date()).isEqualTo(day("2027-03-25"));
            assertThat(e.late()).isTrue();
            assertThat(e.amount().format()).isEqualTo("-€30.00");
        });
        assertThat(events(estimate, Forecast.Kind.RESERVATION)).singleElement().satisfies(e -> {
            assertThat(e.date()).isEqualTo(day("2027-03-25"));
            assertThat(e.late()).isTrue();
            assertThat(e.amount().format()).isEqualTo("-€600.00");
        });
    }

    @Test
    void aPaidASkippedAPausedAndAnEndedFixedCostDoNotCountThisMonth() {
        FixedCost paid = fixed("Example Energy", "80.00", Rhythm.MONTHLY, "2027-03-20");
        h.fixedCosts.tick(paid.id());
        FixedCost skipped = fixed("Example Telecom", "25.00", Rhythm.MONTHLY, "2027-03-21");
        h.fixedCosts.skip(skipped.id(), YearMonth.of(2027, 3));
        FixedCost paused = fixed("Example Gym", "30.00", Rhythm.MONTHLY, "2027-03-22");
        h.fixedCosts.pause(paused.id());
        FixedCost ended = fixed("Example Insurance", "40.00", Rhythm.MONTHLY, "2027-01-23");
        h.fixedCosts.end(ended.id(), day("2027-03-12"));

        List<Forecast.Event> events = events(estimate(), Forecast.Kind.FIXED_COST);

        assertThat(events).filteredOn(e -> e.date().getMonthValue() == 3).isEmpty();
        assertThat(events).extracting(Forecast.Event::label).as("a skip is for one month; a pause and an end are for good")
                .containsExactlyInAnyOrder("Example Energy", "Example Energy", "Example Energy", "Example Telecom", "Example Telecom",
                        "Example Telecom");
    }

    @Test
    void aFixedCostPaidByAMatchedPaymentDoesNotCountUntilTheOwnerUnticksIt() {
        FixedCost energy = h.fixedCosts.create("Example Energy", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2027-03-12"), "Example Energy",
                "NL10SHOP0000000101", null);
        long payment = book(everyday, "2027-03-09", -8_000, 0, "NL10SHOP0000000101");
        h.fixedCosts.matchPayments();
        assertThat(h.fixedCosts.month(energy.id()).isPaidByMatch()).as("the payment was matched").isTrue();

        assertThat(events(estimate(), Forecast.Kind.FIXED_COST)).extracting(Forecast.Event::date)
                .as("paid by the match: March is not counted").doesNotContain(day("2027-03-12")).contains(day("2027-04-12"));

        h.fixedCosts.untick(energy.id());

        assertThat(events(estimate(), Forecast.Kind.FIXED_COST)).extracting(Forecast.Event::date)
                .as("unticked after a match: still to come").contains(day("2027-03-12"));
        assertThat(payment).isPositive();
    }

    @Test
    void aFixedCostOfAnAccountThatIsNotCountedIsLeftOutAndOneWithoutAnAccountCounts() {
        Account savings = h.accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, null);
        h.accounts.addBalance(savings.id(), Money.eur(500_000), day("2027-03-10"));
        h.fixedCosts.create("Savings plan", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, day("2027-03-15"), null, null, savings.id());
        h.fixedCosts.create("From the everyday account", Scope.PRIVATE, eur("10.00"), Rhythm.MONTHLY, day("2027-03-16"), null, null,
                everyday.id());
        fixed("Example Gym", "30.00", Rhythm.MONTHLY, "2027-03-17");

        assertThat(events(estimate(), Forecast.Kind.FIXED_COST)).extracting(Forecast.Event::label).doesNotContain("Savings plan")
                .contains("From the everyday account", "Example Gym");
    }

    @Test
    void aReservationLeavesInFullOnItsDueDateAndOneBeyondTheHorizonIsLeftOut() {
        reservations.create("Holiday", Scope.PRIVATE, eur("600.00"), day("2027-04-20"), false, eur("300.00"));
        reservations.create("Car", Scope.PRIVATE, eur("5000.00"), day("2027-07-01"), false, Money.zero());
        reservations.create("Business tax", Scope.BUSINESS, eur("700.00"), day("2027-04-21"), false, Money.zero());

        List<Forecast.Event> events = events(estimate(), Forecast.Kind.RESERVATION);

        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.label()).isEqualTo("Holiday");
            assertThat(e.date()).isEqualTo(day("2027-04-20"));
            assertThat(e.amount().format()).isEqualTo("-€600.00");
        });
    }

    // ----- budgets

    @Test
    void whatIsLeftOfABudgetIsSpreadOverTheRestOfThisMonthAndTheLimitOverEveryLaterMonth() {
        today("2027-03-22");
        long groceries = category("Groceries");
        budgets.set(groceries, 10_000, "EUR");
        book(everyday, "2027-03-15", -4_000, groceries);

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.BUDGET)).as("10 days left including today").hasSize(10 + 30 + 31 + 30).first()
                .satisfies(e -> assertThat(e.date()).isEqualTo(day("2027-03-22")));
        assertThat(points(estimate)).containsExactly("2027-03-29 €952.00", "2027-03-31 €940.00", "2027-04-30 €840.00", "2027-05-31 €740.00",
                "2027-06-30 €640.00");
    }

    @Test
    void aBudgetThatIsAlreadyOverAddsNothingForTheRestOfThisMonthButItsLimitCountsAfter() {
        today("2027-03-22");
        long groceries = category("Groceries");
        budgets.set(groceries, 10_000, "EUR");
        book(everyday, "2027-03-15", -15_000, groceries);

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.BUDGET)).allSatisfy(e -> assertThat(e.date()).isAfter(day("2027-03-31")));
        assertThat(points(estimate).get(1)).isEqualTo("2027-03-31 €1,000.00");
    }

    // ----- a fixed cost inside a budget (issue #208)

    private long sport() {
        long id = h.categories.add("Sport", Scope.PRIVATE).id();
        budgets.set(id, 10_000, "EUR");
        return id;
    }

    private FixedCost fixedIn(long category, String name, String amount, Rhythm rhythm, String firstDue, Long account) {
        return h.fixedCosts.create(name, Scope.PRIVATE, eur(amount), rhythm, day(firstDue), null, null, account, category);
    }

    /** What the budget events of one month add up to, in cents (negative: money leaving). */
    private long budgetCents(ForecastService.Estimate estimate, YearMonth month) {
        return events(estimate, Forecast.Kind.BUDGET).stream().filter(e -> YearMonth.from(e.date()).equals(month))
                .mapToLong(e -> e.amount().cents()).sum();
    }

    private long fixedCents(ForecastService.Estimate estimate, YearMonth month) {
        return events(estimate, Forecast.Kind.FIXED_COST).stream().filter(e -> YearMonth.from(e.date()).equals(month))
                .mapToLong(e -> e.amount().cents()).sum();
    }

    @Test
    void aChargeThatArrivedWithoutBeingMatchedIsNeitherALateFixedCostNorLostFromTheBudgetSpread() {
        long sport = sport();
        today("2027-03-25");
        h.fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("50.00"), Rhythm.MONTHLY, day("2027-03-15"), "Example Telecom",
                "NL53SHOP0000000103", null, sport);
        book(everyday, "2027-03-16", -3_000, sport);

        ForecastService.Estimate estimate = estimate();

        assertThat(h.fixedCosts.links()).as("never matched: it is more than a tenth off").isEmpty();
        assertThat(fixedCents(estimate, YearMonth.of(2027, 3))).as("no late fixed cost event for the paid month").isZero();
        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).as("the budget keeps 100.00 - 30.00, nothing is committed").isEqualTo(-7_000);
    }

    @Test
    void nextMonthsChargeThatAlreadyArrivedProducesNoFixedCostEvent() {
        today("2027-06-28");
        h.fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("50.00"), Rhythm.MONTHLY, day("2027-01-02"), "Example Telecom",
                "NL53SHOP0000000103", null);
        book(everyday, "2027-06-27", -6_000, 0);

        assertThat(events(estimate(), Forecast.Kind.FIXED_COST)).extracting(Forecast.Event::date).doesNotContain(day("2027-07-02"));
    }

    @Test
    void aFixedCostInABudgetsCategoryIsTakenOutOfThatBudgetsSpreadAndStillLeavesInFull() {
        long sport = sport();
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-15", null);

        ForecastService.Estimate estimate = estimate();

        for (int month = 4; month <= 6; month++) {
            assertThat(budgetCents(estimate, YearMonth.of(2027, month))).as("budget in month " + month).isEqualTo(-5_000);
            assertThat(fixedCents(estimate, YearMonth.of(2027, month))).as("fixed cost in month " + month).isEqualTo(-5_000);
        }
        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).as("this month, nothing spent yet").isEqualTo(-5_000);
        assertThat(points(estimate)).as("100.00 lower each month, not 150.00").containsExactly("2027-03-17 €931.82", "2027-03-24 €915.91",
                "2027-03-31 €900.00", "2027-04-30 €800.00", "2027-05-31 €700.00", "2027-06-30 €600.00");
    }

    @Test
    void eachBudgetSaysHowMuchItLeavesAfterTheFixedCostsOfItsCategory() {
        long sport = sport();
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-15", null);
        fixedIn(sport, "Example Club", "60.00", Rhythm.QUARTERLY, "2027-01-15", null);

        ForecastService.Estimate estimate = estimate();

        assertThat(estimate.budgetTakes()).extracting(t -> t.category() + " " + t.month() + " " + t.left().format() + " " + t.fixedCosts().format())
                .containsExactly("Sport 2027-03 €50.00 €50.00", "Sport 2027-04 €0.00 €110.00",
                        "Sport 2027-05 €50.00 €50.00", "Sport 2027-06 €50.00 €50.00");
    }

    @Test
    void aBudgetWithoutAFixedCostInItsCategoryHasNoTakeAndAHiddenForecastHasNone() {
        long groceries = category("Groceries");
        budgets.set(groceries, 10_000, "EUR");
        assertThat(estimate().budgetTakes()).isEmpty();
    }

    @Test
    void aFixedCostThatIsATransferToAnOwnIbanStillLeavesInFullButTakesNothingOutOfTheBudgetsSpread() {
        long sport = sport();
        h.jdbc.sql("insert into own_iban (iban, name, scope, created_at) values ('NL24XMPL0000000002', 'Own savings', 'private', '2027-01-01T10:00:00Z')")
                .update();
        h.fixedCosts.create("Monthly saving", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-15"), "Own savings", "NL24 XMPL 0000 0000 02",
                null, sport);
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-16", null);

        ForecastService.Estimate estimate = estimate();

        for (int month = 3; month <= 6; month++) {
            assertThat(fixedCents(estimate, YearMonth.of(2027, month))).as("both leave in full in month " + month).isEqualTo(-7_500);
            assertThat(budgetCents(estimate, YearMonth.of(2027, month))).as("only the gym is taken out of the spread in month " + month)
                    .isEqualTo(-5_000);
        }
        assertThat(events(estimate, Forecast.Kind.FIXED_COST)).extracting(e -> e.label() + " " + e.amount().format()).contains("Monthly saving -€25.00");
    }

    @Test
    void aFixedCostMarkedAsATransferByHandLeavesInFullButTakesNothingOutOfTheBudgetsSpread() {
        long sport = sport();
        h.fixedCosts.create("Monthly move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-15"), null, null, null, sport, true);
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-16", null);

        ForecastService.Estimate estimate = estimate();

        for (int month = 3; month <= 6; month++) {
            assertThat(fixedCents(estimate, YearMonth.of(2027, month))).as("both leave in full in month " + month).isEqualTo(-7_500);
            assertThat(budgetCents(estimate, YearMonth.of(2027, month))).as("only the gym is taken out of the spread in month " + month)
                    .isEqualTo(-5_000);
        }
        assertThat(events(estimate, Forecast.Kind.FIXED_COST)).extracting(e -> e.label() + " " + e.amount().format()).contains("Monthly move -€25.00");
    }

    // ----- a fixed cost between two counted accounts (issue #453)

    private static final String CURRENT_A = "NL51XMPL0000000001";
    private static final String CURRENT_B = "NL12XMPL0000000005";

    private Account withIban(String name, Kind kind, String iban, long cents) {
        Account account = h.accounts.addManual(name, Scope.PRIVATE, kind, iban);
        h.accounts.addBalance(account.id(), Money.eur(cents), LocalDate.parse("2027-03-10"));
        return account;
    }

    private FixedCost monthlyTransfer(Long from, String counterpartyIban, Long category) {
        return h.fixedCosts.create("Monthly move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-15"), "Own account",
                counterpartyIban, from, category);
    }

    private void assertNoMoveEvent(ForecastService.Estimate estimate) {
        assertThat(events(estimate, Forecast.Kind.FIXED_COST)).extracting(Forecast.Event::label).doesNotContain("Monthly move");
    }

    private void assertMoveLeavesInFull(ForecastService.Estimate estimate) {
        for (int month = 3; month <= 6; month++) {
            assertThat(fixedCents(estimate, YearMonth.of(2027, month))).as("leaves in full in month " + month).isEqualTo(-2_500);
        }
    }

    @Test
    void aFixedCostBetweenTwoCountedAccountsLeavesNothingEvenWhenTheIbanIsTypedWithSpacesAndLowerCase() {
        Account a = withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        withIban("Sample Savings Bank current B", Kind.CURRENT, CURRENT_B, 30_000);
        monthlyTransfer(a.id(), "nl12 xmpl 0000 0000 05", null);

        ForecastService.Estimate estimate = estimate();

        assertNoMoveEvent(estimate);
        assertThat(points(estimate)).as("nothing leaves the counted total").containsExactly("2027-03-17 €1,800.00", "2027-03-24 €1,800.00",
                "2027-03-31 €1,800.00", "2027-04-30 €1,800.00", "2027-05-31 €1,800.00", "2027-06-30 €1,800.00");
    }

    @Test
    void aFixedCostWithNoAccountPaidToACountedAccountLeavesNothing() {
        withIban("Sample Savings Bank current B", Kind.CURRENT, CURRENT_B, 30_000);
        monthlyTransfer(null, CURRENT_B, null);

        assertNoMoveEvent(estimate());
    }

    @Test
    void aFixedCostToASavingsBusinessArchivedOrListedOwnAccountStillLeavesInFull() {
        Account a = withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        withIban("Example Bank savings", Kind.SAVINGS, "NL24XMPL0000000002", 10_000);
        Account business = h.accounts.addManual("Example business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        h.accounts.addBalance(business.id(), Money.eur(10_000), LocalDate.parse("2027-03-10"));
        Account archived = withIban("Old current", Kind.CURRENT, CURRENT_B, 10_000);
        h.accounts.archive(archived.id());
        h.jdbc.sql("insert into own_iban (iban, name, scope, created_at) values ('NL10SHOP0000000101', 'Listed', 'private', '2027-01-01T10:00:00Z')")
                .update();

        for (String iban : List.of("NL24XMPL0000000002", "NL94XMPL0000000003", CURRENT_B, "NL10SHOP0000000101")) {
            FixedCost move = monthlyTransfer(a.id(), iban, null);
            assertMoveLeavesInFull(estimate());
            h.fixedCosts.remove(move.id());
        }
    }

    @Test
    void aFixedCostToTheIbanOfItsOwnAccountStillLeavesInFull() {
        Account a = withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        monthlyTransfer(a.id(), CURRENT_A, null);

        assertMoveLeavesInFull(estimate());
    }

    @Test
    void aTransferBetweenCountedAccountsTakesNothingOutOfABudgetsSpreadAndAddsNoEvent() {
        long sport = sport();
        withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        Account b = withIban("Sample Savings Bank current B", Kind.CURRENT, CURRENT_B, 30_000);
        h.fixedCosts.create("Monthly move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-15"), "Own account", CURRENT_A, b.id(), sport);
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-16", null);

        ForecastService.Estimate estimate = estimate();

        assertNoMoveEvent(estimate);
        for (int month = 3; month <= 6; month++) {
            assertThat(fixedCents(estimate, YearMonth.of(2027, month))).as("only the gym leaves in month " + month).isEqualTo(-5_000);
            assertThat(budgetCents(estimate, YearMonth.of(2027, month))).as("only the gym comes out of the spread in month " + month)
                    .isEqualTo(-5_000);
        }
    }

    // ----- a fixed cost from an account that is not counted to a counted account (issue #480)

    @Test
    void aFixedCostOfASavingsAccountPaidToACountedAccountComesInAndTakesNothingOutOfABudget() {
        long sport = sport();
        withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        Account savings = withIban("Example Bank savings", Kind.SAVINGS, "NL24XMPL0000000002", 10_000);
        h.fixedCosts.create("Monthly move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-15"), "Own account", "nl51 xmpl 0000 0000 01",
                savings.id(), sport);

        ForecastService.Estimate estimate = estimate();

        for (int month = 3; month <= 6; month++) {
            int inMonth = month;
            assertThat(events(estimate, Forecast.Kind.TRANSFER_IN).stream().filter(e -> e.date().getMonthValue() == inMonth)
                    .mapToLong(e -> e.amount().cents()).sum()).as("comes in once in month " + month).isEqualTo(2_500);
        }
        assertThat(events(estimate, Forecast.Kind.TRANSFER_IN)).extracting(Forecast.Event::label).containsOnly("Monthly move");
        assertThat(events(estimate, Forecast.Kind.FIXED_COST)).as("it is not a fixed cost that leaves").isEmpty();
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).as("a budget's spread is not changed").isEqualTo(-10_000);
    }

    @Test
    void aFixedCostBetweenTwoAccountsThatAreNotCountedOrToOneThatIsNotCountedAddsNothing() {
        withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        Account savings = withIban("Example Bank savings", Kind.SAVINGS, "NL24XMPL0000000002", 10_000);
        Account loan = withIban("Example Bank loan", Kind.DEBT, "NL67XMPL0000000004", 10_000);
        h.fixedCosts.create("Loan payment", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-15"), "Own account", "NL67XMPL0000000004",
                savings.id(), null);
        h.fixedCosts.create("Saving", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, day("2027-03-16"), "Own account", "NL24XMPL0000000002",
                loan.id(), null);
        h.fixedCosts.create("Own account to itself", Scope.PRIVATE, eur("35.00"), Rhythm.MONTHLY, day("2027-03-17"), "Own account",
                "NL24XMPL0000000002", savings.id(), null);

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.TRANSFER_IN)).isEmpty();
        assertThat(events(estimate, Forecast.Kind.FIXED_COST)).isEmpty();
    }

    @Test
    void anOverdueTransferInCountsForNothingAndAPaidOrSkippedOrPausedOneDoesNotCount() {
        withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        Account savings = withIban("Example Bank savings", Kind.SAVINGS, "NL24XMPL0000000002", 10_000);
        FixedCost overdue = h.fixedCosts.create("Overdue move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, day("2027-03-02"), "Own account",
                CURRENT_A, savings.id(), null);
        FixedCost paused = h.fixedCosts.create("Paused move", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, day("2027-03-20"), "Own account",
                CURRENT_A, savings.id(), null);
        h.fixedCosts.pause(paused.id());

        ForecastService.Estimate estimate = estimate();

        // Its date has passed and the savings account shows no payment: the credit may already be in the counted balance, so it adds nothing.
        // Its later months still come in (it is a monthly one); only the March charge, whose day has passed, is left out.
        assertThat(events(estimate, Forecast.Kind.TRANSFER_IN)).filteredOn(e -> e.label().equals("Overdue move"))
                .extracting(Forecast.Event::date).isNotEmpty().allMatch(d -> d.isAfter(day("2027-03-10")));
        assertThat(events(estimate, Forecast.Kind.TRANSFER_IN)).extracting(Forecast.Event::label).doesNotContain("Paused move");
        h.fixedCosts.tick(overdue.id());
        assertThat(events(estimate(), Forecast.Kind.TRANSFER_IN)).filteredOn(e -> e.date().getMonthValue() == 3).isEmpty();
    }

    // ----- what the page says about what the forecast rests on (issues #481, #505, #506)

    @Test
    void aFixedCostBetweenTwoCountedAccountsIsNamedAsLeftOutAndOneThatLeavesOrComesInIsNot() {
        Account a = withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        Account b = withIban("Sample Savings Bank current B", Kind.CURRENT, CURRENT_B, 30_000);
        Account savings = withIban("Example Bank savings", Kind.SAVINGS, "NL24XMPL0000000002", 10_000);
        monthlyTransfer(a.id(), CURRENT_B, null);
        h.fixedCosts.create("Move without account", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, day("2027-03-16"), "Own account", CURRENT_A, null, null);
        h.fixedCosts.create("Saving", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, day("2027-03-17"), "Own account", "NL24XMPL0000000002",
                b.id(), null);
        h.fixedCosts.create("Money back", Scope.PRIVATE, eur("40.00"), Rhythm.MONTHLY, day("2027-03-18"), "Own account", CURRENT_A, savings.id(), null);
        fixed("Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-19");

        assertThat(estimate().notes().leftOutTransfers()).containsExactly("Monthly move", "Move without account");
    }

    @Test
    void aTransferBetweenCountedAccountsThatIsPausedIsNotNamedAsLeftOut() {
        Account a = withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        withIban("Sample Savings Bank current B", Kind.CURRENT, CURRENT_B, 30_000);
        monthlyTransfer(a.id(), CURRENT_B, null);
        h.fixedCosts.pause(h.fixedCosts.create("Paused move", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, day("2027-03-16"), "Own account", CURRENT_B,
                a.id(), null).id());

        assertThat(estimate().notes().leftOutTransfers()).containsExactly("Monthly move");
    }

    @Test
    void theAverageOfEachCategoryWithoutABudgetIsSaidPerMonthAndABudgetedOneIsNot() {
        long eatingOut = category("Eating out");
        long groceries = category("Groceries");
        budgets.set(groceries, 20_000, "EUR");
        threeMonths(eatingOut, 12_000, 8_000, 10_000);
        threeMonths(groceries, 5_000, 5_000, 5_000);
        book(everyday, "2027-01-06", -3_000);

        List<ForecastService.AverageUsed> averages = estimate().notes().averages();

        assertThat(averages).extracting(a -> a.category() + " " + a.average().format()).containsExactly("Eating out €100.00", " €10.00");
    }

    @Test
    void withoutHistoryNoAverageIsListed() {
        assertThat(estimate().notes().averages()).isEmpty();
    }

    @Test
    void withoutHistoryNoGapIsSaid() {
        assertThat(estimate().notes().gaps()).isEmpty();
    }

    @Test
    void anAccountThatStartsLateMakesTheAveragesIncompleteAndSaysSo() {
        long eatingOut = category("Eating out");
        threeMonths(eatingOut, 12_000, 8_000, 10_000);
        Account second = account("Sample Savings Bank second", 10_000);
        book(second, "2027-02-05", -1_000, eatingOut);

        assertThat(estimate().notes().gaps()).extracting(gap -> gap.why().name() + " " + gap.accountName())
                .contains("STARTS_LATE Sample Savings Bank second");
    }

    @Test
    void withoutAGapTheAveragesAreNotMarkedIncomplete() {
        long eatingOut = category("Eating out");
        threeMonths(eatingOut, 12_000, 8_000, 10_000);

        assertThat(estimate().notes().averages()).isNotEmpty();
        assertThat(estimate().notes().gaps()).isEmpty();
    }

    @Test
    void theFigureFollowsTheNextReadAndNothingIsStored() {
        Account a = withIban("Example Bank current A", Kind.CURRENT, CURRENT_A, 50_000);
        Account b = withIban("Sample Savings Bank current B", Kind.CURRENT, CURRENT_B, 30_000);
        monthlyTransfer(a.id(), CURRENT_B, null);
        List<Integer> before = rowCounts();

        assertNoMoveEvent(estimate());
        assertThat(rowCounts()).isEqualTo(before);

        h.accounts.archive(b.id());
        assertMoveLeavesInFull(estimate());
        h.accounts.unarchive(b.id());
        assertNoMoveEvent(estimate());
        assertThat(rowCounts()).isEqualTo(before);
    }

    @Test
    void thisMonthWhatWasSpentAndWhatIsStillToComeAreBothTakenOutOfTheLimit() {
        long sport = sport();
        book(everyday, "2027-03-05", -2_000, sport);
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-15", null);

        assertThat(budgetCents(estimate(), YearMonth.of(2027, 3))).isEqualTo(-3_000);
    }

    @Test
    void aChargeOfThisMonthThatIsAlreadyPaidTakesNothingOut() {
        long sport = sport();
        book(everyday, "2027-03-05", -2_000, sport);
        FixedCost gym = fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-08", null);
        h.fixedCosts.tick(gym.id());

        ForecastService.Estimate estimate = estimate();

        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).isEqualTo(-8_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).as("the next charge is due in April").isEqualTo(-5_000);
    }

    @Test
    void anOverdueUnpaidChargeOfThisMonthIsTakenOutOfThisMonthsSpread() {
        today("2027-03-22");
        long sport = sport();
        fixedIn(sport, "Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-05", null);

        ForecastService.Estimate estimate = estimate();

        assertThat(fixedCents(estimate, YearMonth.of(2027, 3))).isEqualTo(-5_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).isEqualTo(-5_000);
    }

    @Test
    void chargesLargerThanWhatIsLeftOfABudgetLeaveNothingToSpreadAndTheFixedCostStillCountsInFull() {
        long sport = sport();
        fixedIn(sport, "Example Gym", "80.00", Rhythm.MONTHLY, "2027-03-15", null);
        fixedIn(sport, "Example Club", "70.00", Rhythm.MONTHLY, "2027-03-16", null);

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.BUDGET)).isEmpty();
        assertThat(fixedCents(estimate, YearMonth.of(2027, 4))).as("both, in full").isEqualTo(-15_000);
    }

    @Test
    void twoFixedCostsOfTheSameCategoryInOneMonthAreBothTakenOut() {
        long sport = sport();
        fixedIn(sport, "Example Gym", "30.00", Rhythm.MONTHLY, "2027-03-15", null);
        fixedIn(sport, "Example Club", "20.00", Rhythm.MONTHLY, "2027-03-16", null);

        ForecastService.Estimate estimate = estimate();

        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).isEqualTo(-5_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-5_000);
    }

    @Test
    void aQuarterlyFixedCostIsTakenOutOnlyInTheMonthsItIsDue() {
        long sport = sport();
        fixedIn(sport, "Example Club", "60.00", Rhythm.QUARTERLY, "2027-01-15", null);

        ForecastService.Estimate estimate = estimate();

        assertThat(fixedCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-6_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).as("not due this month").isEqualTo(-10_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-4_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 5))).isEqualTo(-10_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 6))).isEqualTo(-10_000);
    }

    @Test
    void aFixedCostWithoutACategoryOrInACategoryWithoutABudgetChangesNoBudget() {
        long sport = sport();
        long music = h.categories.add("Music", Scope.PRIVATE).id();
        fixed("Example Gym", "50.00", Rhythm.MONTHLY, "2027-03-15");
        fixedIn(music, "Example Club", "20.00", Rhythm.MONTHLY, "2027-03-16", null);

        ForecastService.Estimate estimate = estimate();

        assertThat(sport).isNotEqualTo(music);
        for (int month = 3; month <= 6; month++) {
            assertThat(budgetCents(estimate, YearMonth.of(2027, month))).isEqualTo(-10_000);
        }
    }

    @Test
    void aFixedCostThatTheForecastLeavesOutBecauseOfItsAccountDoesNotShrinkTheBudget() {
        long sport = sport();
        Account savings = h.accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, null);
        h.accounts.addBalance(savings.id(), Money.eur(500_000), day("2027-03-10"));
        fixedIn(sport, "Savings plan", "50.00", Rhythm.MONTHLY, "2027-03-15", savings.id());

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.FIXED_COST)).isEmpty();
        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).isEqualTo(-10_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-10_000);
    }

    @Test
    void aSkippedAPausedAndAnEndedFixedCostDoNotShrinkTheBudgetInTheMonthsItHasNoCharge() {
        long sport = sport();
        FixedCost skipped = fixedIn(sport, "Example Gym", "10.00", Rhythm.MONTHLY, "2027-03-15", null);
        h.fixedCosts.skip(skipped.id(), YearMonth.of(2027, 3));
        FixedCost paused = fixedIn(sport, "Example Club", "20.00", Rhythm.MONTHLY, "2027-03-16", null);
        h.fixedCosts.pause(paused.id());
        FixedCost ended = fixedIn(sport, "Example Pool", "30.00", Rhythm.MONTHLY, "2027-01-17", null);
        h.fixedCosts.end(ended.id(), day("2027-03-12"));

        ForecastService.Estimate estimate = estimate();

        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).as("only the skipped one is gone this month, and it takes nothing")
                .isEqualTo(-10_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).as("the skipped one is charged again in April").isEqualTo(-9_000);
        assertThat(fixedCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-1_000);
    }

    // ----- categories without a budget: their average (issue #207)

    /** What the average events of one label add up to in one month, in cents (negative: money leaving). */
    private long averageCents(ForecastService.Estimate estimate, String label, YearMonth month) {
        return events(estimate, Forecast.Kind.AVERAGE).stream().filter(e -> e.label().equals(label))
                .filter(e -> YearMonth.from(e.date()).equals(month)).mapToLong(e -> e.amount().cents()).sum();
    }

    /** Three full months of history (December to February) with the given spending in a category; today is 10 March. */
    private void threeMonths(long category, long december, long january, long february) {
        book(everyday, "2026-12-05", -december, category);
        book(everyday, "2027-01-05", -january, category);
        book(everyday, "2027-02-05", -february, category);
    }

    @Test
    void aCategoryWithoutABudgetSpendsItsAverageWhatIsLeftThisMonthAndAllOfItInEveryLaterMonth() {
        long eatingOut = category("Eating out");
        threeMonths(eatingOut, 12_000, 8_000, 10_000);
        book(everyday, "2027-03-05", -3_000, eatingOut);

        ForecastService.Estimate estimate = estimate();

        assertThat(estimate.averageMonths()).isEqualTo(3);
        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 3))).as("100.00 - 30.00, from today").isEqualTo(-7_000);
        assertThat(events(estimate, Forecast.Kind.AVERAGE)).filteredOn(e -> e.date().getMonthValue() == 3)
                .as("22 days from the 10th to the 31st").hasSize(22).first().satisfies(e -> assertThat(e.date()).isEqualTo(day("2027-03-10")));
        for (int month = 4; month <= 6; month++) {
            assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, month))).as("month " + month).isEqualTo(-10_000);
        }
        assertThat(estimate.result().periods().getLast().balance().format()).as("1,000.00 - 70.00 - 3 * 100.00").isEqualTo("€630.00");
    }

    @Test
    void anAverageThatIsAlreadySpentThisMonthAddsNothingMoreThisMonthButCountsInTheNext() {
        long eatingOut = category("Eating out");
        threeMonths(eatingOut, 12_000, 8_000, 10_000);
        book(everyday, "2027-03-05", -15_000, eatingOut);

        ForecastService.Estimate estimate = estimate();

        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 3))).isZero();
        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 4))).isEqualTo(-10_000);
    }

    @Test
    void aLimitPlannedForALaterMonthIsTheBudgetOfThatMonthAndTheMonthsAfter() {
        long groceries = category("Groceries");
        budgets.set(groceries, 10_000, "EUR");
        budgets.set(groceries, 20_000, "EUR", YearMonth.of(2027, 5));

        ForecastService.Estimate estimate = estimate();

        assertThat(budgetCents(estimate, YearMonth.of(2027, 3))).as("this month, nothing spent").isEqualTo(-10_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-10_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 5))).as("the planned limit from its month on").isEqualTo(-20_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 6))).isEqualTo(-20_000);
    }

    @Test
    void aCategoryWithOnlyAPlannedLimitIsAveragedUntilItsMonthAndBudgetedFromThen() {
        long eatingOut = category("Eating out");
        threeMonths(eatingOut, 12_000, 8_000, 10_000);
        budgets.set(eatingOut, 6_000, "EUR", YearMonth.of(2027, 5));

        ForecastService.Estimate estimate = estimate();

        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 3))).isEqualTo(-10_000);
        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 4))).isEqualTo(-10_000);
        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 5))).as("the budget stands in for it").isZero();
        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 6))).isZero();
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isZero();
        assertThat(budgetCents(estimate, YearMonth.of(2027, 5))).isEqualTo(-6_000);
        assertThat(budgetCents(estimate, YearMonth.of(2027, 6))).isEqualTo(-6_000);
    }

    @Test
    void aBudgetThatEndsInALaterMonthGivesWayToTheAverageFromThatMonth() {
        long groceries = category("Groceries");
        threeMonths(groceries, 12_000, 8_000, 10_000);
        budgets.set(groceries, 15_000, "EUR");
        h.jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2027-05', null, 'EUR', '2027-03-10T12:00:00Z')")
                .param(groceries).update();

        ForecastService.Estimate estimate = estimate();

        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-15_000);
        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 4))).as("still a budget in April").isZero();
        assertThat(budgetCents(estimate, YearMonth.of(2027, 5))).as("the budget has ended").isZero();
        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 5))).isEqualTo(-10_000);
        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 6))).isEqualTo(-10_000);
        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 3))).as("this month it is still the budget's").isZero();
    }

    @Test
    void aPlannedLimitOfACategoryArchivedSinceCountsForNothing() {
        long eatingOut = category("Eating out");
        budgets.set(eatingOut, 6_000, "EUR", YearMonth.of(2027, 5));
        h.categories.archive(eatingOut);

        assertThat(budgetCents(estimate(), YearMonth.of(2027, 5))).isZero();
    }

    @Test
    void aCategoryWithABudgetGetsItsBudgetAndNoAverage() {
        long groceries = category("Groceries");
        budgets.set(groceries, 10_000, "EUR");
        threeMonths(groceries, 30_000, 30_000, 30_000);

        ForecastService.Estimate estimate = estimate();

        assertThat(events(estimate, Forecast.Kind.AVERAGE)).extracting(Forecast.Event::label).doesNotContain("Groceries");
        assertThat(budgetCents(estimate, YearMonth.of(2027, 4))).isEqualTo(-10_000);
    }

    @Test
    void spendingPaidByTheBusinessThroughTheBookkeepingAccountIsNotAveragedBecauseItLeavesNoPrivateAccount() {
        Account bookkeeping = h.accounts.ensureBookkeepingAccount();
        for (String date : List.of("2026-12-05", "2027-01-05", "2027-02-05")) {
            h.transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(day(date), null, -15_000, "EUR",
                    "Corner Grocery", null, "Fictional purchase", TransactionStatus.BOOKED, "exp-" + date, "raw")), day("2027-03-01"),
                    finances.accounts.Removal.GUARDED);
        }

        assertThat(events(estimate(), Forecast.Kind.AVERAGE)).as("150.00 a month paid by the business lowers no private balance").isEmpty();
    }

    @Test
    void spendingWithoutACategoryIsItsOwnAverageLineUnderAnEmptyLabel() {
        threeMonths(0, 6_000, 6_000, 6_000);

        ForecastService.Estimate estimate = estimate();

        assertThat(averageCents(estimate, "", YearMonth.of(2027, 4))).isEqualTo(-6_000);
        assertThat(events(estimate, Forecast.Kind.AVERAGE)).extracting(Forecast.Event::label).containsOnly("");
    }

    @Test
    void theAverageLeavesOutRowsMatchedToAFixedCostTransfersAndIncomeButCountsAnUntickedMatch() {
        long groceries = category("Groceries");
        h.fixedCosts.create("Example Energy", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2026-12-12"), "Example Energy",
                "NL10SHOP0000000101", null);
        income.create("Monthly subsidy", IncomeKind.IRREGULAR, null, null, null, null, "Example Client BV", "NL53SHOP0000000103");
        for (String month : new String[] {"2026-12", "2027-01", "2027-02", "2027-03"}) {
            book(everyday, month + "-05", -2_000, groceries);
            book(everyday, month + "-11", -8_000, groceries, "NL10SHOP0000000101");
        }
        long transfer = book(everyday, "2027-01-20", -50_000, groceries);
        h.jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        book(everyday, "2027-02-20", 90_000, groceries, "NL53SHOP0000000103");
        h.fixedCosts.matchPayments();
        assertThat(h.fixedCosts.matchedTransactions()).as("the four energy payments are matched").hasSize(4);

        ForecastService.Estimate estimate = estimate();

        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 4))).as("only the 20.00 a month of everyday shopping")
                .isEqualTo(-2_000);
        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 3))).as("this month's matched 80.00 is not spent either")
                .isEqualTo(-(2_000 - 2_000));

        h.jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-12', '2026-12-20T08:00:00Z')")
                .param(h.fixedCosts.all().getFirst().id()).update();

        assertThat(averageCents(estimate(), "Groceries", YearMonth.of(2027, 4))).as("December's unticked 80.00 is spending again: (100 + 20 + 20) / 3")
                .isEqualTo(-4_667);
    }

    @Test
    void aBookedPaymentOfAFixedCostThatWasNeverMatchedIsNotAveragedEitherButAnUntickedOneIs() {
        long groceries = category("Groceries");
        h.fixedCosts.create("Example Energy", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2026-12-12"), "Example Energy",
                "NL10SHOP0000000101", null);
        for (String month : new String[] {"2026-12", "2027-01", "2027-02", "2027-03"}) {
            book(everyday, month + "-05", -2_000, groceries);
            book(everyday, month + "-11", -9_800, groceries, "NL10SHOP0000000101");
        }
        h.fixedCosts.matchPayments();
        assertThat(h.fixedCosts.matchedTransactions()).as("98.00 is more than a tenth off 80.00: nothing is matched").isEmpty();

        ForecastService.Estimate estimate = estimate();

        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 4))).as("the 98.00 payments are the fixed cost's, not everyday shopping")
                .isEqualTo(-2_000);
        assertThat(averageCents(estimate, "Groceries", YearMonth.of(2027, 3))).as("March's 98.00 is not spent either").isZero();

        h.jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-12', '2026-12-20T08:00:00Z')")
                .param(h.fixedCosts.all().getFirst().id()).update();

        assertThat(averageCents(estimate(), "Groceries", YearMonth.of(2027, 4))).as("December's unticked 98.00 is spending again: (118 + 20 + 20) / 3")
                .isEqualTo(-5_267);
    }

    @Test
    void anUnmatchedPaymentOfAPausedFixedCostOrOfAMonthTheOwnerSkippedIsStillAveragedButOneOfAFixedCostWithoutACounterpartyIsNot() {
        long groceries = category("Groceries");
        h.fixedCosts.pause(h.fixedCosts.create("Example Energy", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2026-12-12"), "Example Energy",
                "NL10SHOP0000000101", null).id());
        FixedCost telecom = h.fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2026-12-12"), "Example Telecom",
                "NL80SHOP0000000102", null);
        h.fixedCosts.create("No counterparty", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2026-12-12"), null, null, null);
        for (String month : new String[] {"2026-12", "2027-01", "2027-02"}) {
            book(everyday, month + "-11", -9_800, groceries, "NL10SHOP0000000101");
            book(everyday, month + "-12", -9_800, groceries, "NL80SHOP0000000102");
            h.jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, ?, '2027-03-01T08:00:00Z')")
                    .params(telecom.id(), month).update();
        }

        assertThat(h.fixedCosts.arrivedPayments(YearMonth.of(2026, 12), YearMonth.of(2027, 3))).as("paused and skipped: ordinary spending").isEmpty();
    }

    /** The charges of all fixed costs come from one read: each cost still gets its own only. */
    @Test
    void everyFixedCostFindsOnlyThePaymentsOfItsOwnCounterpartyAndAccount() {
        long groceries = category("Groceries");
        Account other = account("Sample Savings Bank current", 50_000);
        h.fixedCosts.create("By name", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2027-01-12"), "Example  ENERGY", null, null);
        h.fixedCosts.create("By IBAN on one account", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2027-01-12"), "Example Telecom",
                "NL80SHOP0000000102", other.id());
        h.fixedCosts.create("By the clean IBAN", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, day("2027-01-12"), null, "NL53SHOP0000000103", null);
        long byName = book(everyday, "2027-02-11", -9_800, groceries, "NL10SHOP0000000101");
        h.jdbc.sql("update transactions set counterparty_name = 'example energy' where id = ?").param(byName).update();
        long onItsAccount = book(other, "2027-02-12", -9_700, groceries, "NL80SHOP0000000102");
        book(everyday, "2027-02-12", -9_600, groceries, "NL80SHOP0000000102");
        long clean = book(everyday, "2027-02-13", -9_500, groceries, "NL10SHOP0000000101");
        long notDerived = book(everyday, "2027-02-14", -9_400, groceries, "NL10SHOP0000000101");
        h.jdbc.sql("update transactions set counterparty_name = 'Card reader', clean_counterparty_iban = 'nl53 shop 0000000103', clean_version = 1 where id = ?")
                .param(clean).update();
        h.jdbc.sql("update transactions set counterparty_name = 'Card reader', clean_counterparty_iban = 'NL53SHOP0000000103', clean_version = null where id = ?")
                .param(notDerived).update();
        book(everyday, "2027-02-25", -9_300, groceries, "NL53SHOP0000000103"); // of the counterparty, outside the week around the date

        assertThat(h.fixedCosts.arrivedPayments(YearMonth.of(2027, 2), YearMonth.of(2027, 2))).containsExactlyInAnyOrder(byName, onItsAccount, clean);
    }

    @Test
    void refundsLargerThanTheSpendingGiveNoAverageAndNoHistoryGivesNone() {
        long eatingOut = category("Eating out");
        book(everyday, "2026-12-05", -1_000, eatingOut);
        book(everyday, "2027-01-05", 5_000, eatingOut);
        book(everyday, "2027-02-05", 100, eatingOut);

        assertThat(events(estimate(), Forecast.Kind.AVERAGE)).as("an average below zero counts as nothing").isEmpty();
    }

    @Test
    void withoutAFullMonthOfHistoryThereIsNoAverageAndTheRestIsUnchanged() {
        long eatingOut = category("Eating out");
        book(everyday, "2027-03-05", -3_000, eatingOut);
        allowance();

        ForecastService.Estimate estimate = estimate();

        assertThat(estimate.averageMonths()).isZero();
        assertThat(events(estimate, Forecast.Kind.AVERAGE)).isEmpty();
        assertThat(events(estimate, Forecast.Kind.INCOME)).isNotEmpty();
    }

    @Test
    void onlyTheLastTwelveFullMonthsCount() {
        long eatingOut = category("Eating out");
        for (YearMonth month = YearMonth.of(2025, 12); month.isBefore(YearMonth.of(2027, 3)); month = month.plusMonths(1)) {
            book(everyday, month.atDay(5).toString(), month.isBefore(YearMonth.of(2026, 3)) ? -90_000 : -10_000, eatingOut);
        }

        ForecastService.Estimate estimate = estimate();

        assertThat(estimate.averageMonths()).isEqualTo(12);
        assertThat(averageCents(estimate, "Eating out", YearMonth.of(2027, 4))).isEqualTo(-10_000);
    }

    @Test
    void anArchivedCategoryWithoutABudgetAddsNothing() {
        long old = h.categories.add("Old habit", Scope.PRIVATE).id();
        threeMonths(old, 9_000, 9_000, 9_000);
        h.categories.archive(old);

        assertThat(events(estimate(), Forecast.Kind.AVERAGE)).extracting(Forecast.Event::label).doesNotContain("Old habit");
    }

    @Test
    void anAverageWhoseSumDoesNotFitIsNotShownAndNeverWrapsAround() {
        long eatingOut = category("Eating out");
        threeMonths(eatingOut, Long.MAX_VALUE / 2, Long.MAX_VALUE / 2, Long.MAX_VALUE / 2);

        ForecastService.Estimate estimate = forecast.estimate();

        assertThat(estimate.shown()).isFalse();
        assertThat(estimate.reason()).isEqualTo(BuildUp.Hidden.TOO_LARGE);
    }

    private long category(String name) {
        return h.categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    // ----- no forecast

    @Test
    void withoutAPrivateCurrentAccountOrWithoutABalanceThereIsNoForecastAndNeverAWarning() {
        h.accounts.archive(everyday.id());
        ForecastService.Estimate none = forecast.estimate();
        assertThat(none.shown()).isFalse();
        assertThat(none.reason()).isEqualTo(BuildUp.Hidden.NO_PRIVATE_CURRENT_ACCOUNT);
        assertThat(forecast.warns(none)).isFalse();

        h.accounts.addManual("Without a balance", Scope.PRIVATE, Kind.CURRENT, null);
        ForecastService.Estimate noBalance = forecast.estimate();
        assertThat(noBalance.shown()).isFalse();
        assertThat(noBalance.reason()).isEqualTo(BuildUp.Hidden.NO_BALANCE_YET);
        assertThat(noBalance.hiddenLabels()).containsExactly("Without a balance");
        assertThat(forecast.warns(noBalance)).isFalse();
    }

    @Test
    void aSumThatDoesNotFitIsAReasonAndNotAWrappedAroundFigure() {
        h.accounts.archive(everyday.id());
        account("Everything", Long.MAX_VALUE - 5);
        allowance();

        ForecastService.Estimate estimate = forecast.estimate();

        assertThat(estimate.shown()).isFalse();
        assertThat(estimate.reason()).isEqualTo(BuildUp.Hidden.TOO_LARGE);
        assertThat(estimate.start()).as("no amount is shown").isNull();
        assertThat(forecast.warns(estimate)).isFalse();
    }

    // ----- the threshold

    @Test
    void theOverviewWarnsBelowZeroAndStrictlyBelowTheThreshold() {
        reservations.create("Holiday", Scope.PRIVATE, eur("1000.00"), day("2027-03-20"), false, Money.zero());
        reservations.create("Paid back", Scope.PRIVATE, eur("0.01"), day("2027-03-21"), false, Money.zero());

        assertThat(forecast.warns(estimate())).as("-0.01 is below zero").isTrue();

        ForecastService threshold = forecastWith("1500");
        assertThat(threshold.warnBelow().format()).isEqualTo("€1,500.00");
        assertThat(threshold.warns(withLowest("1500.00"))).as("exactly the threshold").isFalse();
        assertThat(threshold.warns(withLowest("1499.99"))).isTrue();
        assertThat(forecast.warns(withLowest("0.00"))).as("threshold 0: exactly zero").isFalse();
        assertThat(forecast.warns(withLowest("-0.01"))).isTrue();
    }

    /** An estimate whose lowest point is the start balance, which is all that matters to the warning. */
    private ForecastService.Estimate withLowest(String amount) {
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur(amount), List.of(), List.of(day("2027-03-31")));
        return new ForecastService.Estimate(day("2027-03-10"), eur(amount), result, null, List.of(), headlines.headlines().privateNumber(),
                Optional.empty(), 0);
    }

    @Test
    void aThresholdThatIsNotAWholeNumberOfEurosFromZeroToAMillionStopsTheStartNamingTheProperty() {
        for (String bad : new String[] {"-1", "1000001", "abc", "", "1.5"}) {
            assertThatThrownBy(() -> forecastWith(bad)).as("'" + bad + "'").isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("finances.forecast.warn-below-euros");
        }
        assertThat(forecastWith("0").warnBelow().cents()).isZero();
        assertThat(forecastWith(" 1000000 ").warnBelow().format()).isEqualTo("€1,000,000.00");
    }

    // ----- age

    @Test
    void aStaleStartAccountMarksTheForecastStale() {
        today("2027-03-10");
        assertThat(estimate().startStale()).as("a balance of today is not stale").isFalse();

        today("2027-09-10");

        assertThat(forecast.estimate().startStale()).as("a balance six months old is stale").isTrue();
    }

    /** Books an incoming (or outgoing) payment of {@code cents} on the account; returns the transaction id. */
    private long book(Account account, String date, long cents) {
        return book(account, date, cents, 0);
    }

    private long book(Account account, String date, long cents, long category) {
        return book(account, date, cents, category, "NL53SHOP0000000103");
    }

    private long book(Account account, String date, long cents, long category, String iban) {
        String reference = "ref-" + (++references);
        h.transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(day(date), null, cents, "EUR", "Example Client BV",
                iban, "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = h.jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id())
                .query(Long.class).single();
        if (category != 0) {
            h.categories.setHand(id, category);
        }
        return id;
    }

    @Test
    void aBillPaidFromAReservationIsNotAveragedAsEverydaySpending() {
        long insurance = h.categories.add("Yearly insurance", null).id();
        book(everyday, "2026-11-02", -1_200, insurance);
        long before = averaged();
        long paid = book(everyday, "2027-02-15", -60_000, insurance);
        assertThat(averaged()).as("an ordinary payment is averaged").isLessThan(before);

        long id = reservations.create("Example Insurance", Scope.PRIVATE, eur("600.00"), day("2027-03-20"), true, null).id();
        reservations.close(id, paid);

        assertThat(averaged()).as("the reservation's payment is not").isEqualTo(before);
    }

    private long averaged() {
        return events(estimate(), Forecast.Kind.AVERAGE).stream().mapToLong(e -> e.amount().cents()).sum();
    }

    @Test
    void paymentsBeforeTheFirstChargeDateOfAFixedCostAreNotAveragedNextToItsCharges() {
        for (String date : List.of("2026-12-20", "2027-01-20", "2027-02-20")) {
            book(everyday, date, -100_000, 0, "NL80SHOP0000000102");
        }
        assertThat(averaged()).isNegative();

        FixedCost rent = h.fixedCosts.create("Example Landlord rent", Scope.PRIVATE, eur("1000.00"), Rhythm.MONTHLY, day("2027-03-20"), "Example Landlord",
                "NL80SHOP0000000102", null);

        assertThat(averaged()).as("the rent leaves as its own charges only").isZero();
        assertThat(h.jdbc.sql("select count(*) from fixed_cost_match where fixed_cost_id = ?").param(rent.id()).query(Integer.class).single())
                .as("nothing is stored for the time before its first charge").isZero();
    }
}
