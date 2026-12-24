package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.data.DataFolder;
import finances.money.Money;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * The money-warning notifications (issue #320): which fact sends what, once, with the owner's switches and threshold, on a real migrated SQLite file
 * and a fake ntfy on this machine. The facts are handed in, so every case is exact. Fictional data only.
 */
class MoneyWarningNotifierTest {

    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");

    @TempDir
    Path folder;

    DataFolder dataFolder;
    JdbcClient jdbc;
    DataSourceTransactionManager manager;
    FakeNtfy ntfy;
    FakeFacts facts;
    BankHarness.MovableClock clock = new BankHarness.MovableClock(NOW);
    NotificationService notifications;
    MoneyWarningNotifier notifier;

    /** The facts a test sets; a step can be made to fail. */
    static final class FakeFacts implements MoneyWarningNotifier.Facts {
        YearMonth month = YearMonth.of(2026, 11);
        List<MoneyWarningNotifier.PassedBudget> budgets = List.of();
        List<MoneyWarningNotifier.NearBudget> near = List.of();
        List<MoneyWarningNotifier.HighSpending> high = List.of();
        MoneyWarningNotifier.Figure figure = new MoneyWarningNotifier.Figure(true, Money.eur(100000), false);
        MoneyWarningNotifier.Figure business = new MoneyWarningNotifier.Figure(false, null, false);
        MoneyWarningNotifier.Forecast forecast = new MoneyWarningNotifier.Forecast(true, false, Money.eur(100000), LocalDate.parse("2026-12-18"), false);
        boolean budgetsFail;
        int reads;

        @Override
        public YearMonth thisMonth() {
            return month;
        }

        @Override
        public List<MoneyWarningNotifier.PassedBudget> passedBudgets() {
            reads++;
            if (budgetsFail) {
                throw new IllegalStateException("Going out Corner Grocery 1,234.56 NL51XMPL0000000001");
            }
            return budgets;
        }

        @Override
        public List<MoneyWarningNotifier.NearBudget> nearBudgets() {
            reads++;
            return near;
        }

        @Override
        public List<MoneyWarningNotifier.HighSpending> highSpending() {
            return high;
        }

        @Override
        public MoneyWarningNotifier.Figure freeToSpend() {
            reads++;
            return figure;
        }

        @Override
        public MoneyWarningNotifier.Figure businessAvailable() {
            reads++;
            return business;
        }

        @Override
        public MoneyWarningNotifier.Forecast forecast() {
            reads++;
            return forecast;
        }
    }

    @BeforeEach
    void open() throws IOException {
        dataFolder = DataFolder.open(folder.toString());
        SQLiteConfig config = new SQLiteConfig();
        config.setBusyTimeout(5000);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dataFolder.databaseFile());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        ntfy = new FakeNtfy();
        facts = new FakeFacts();
        build(ntfy.url());
    }

    private void build(String url) {
        NtfyClient client = new NtfyClient(new NtfyToken(dataFolder), url, "", Duration.ofSeconds(5));
        notifications = new NotificationService(jdbc, client, clock, manager);
        notifier = new MoneyWarningNotifier(notifications, facts);
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    private static MoneyWarningNotifier.PassedBudget passed(long id, String label, long overByCents) {
        return new MoneyWarningNotifier.PassedBudget(id, label, Money.eur(overByCents), false);
    }

    private static MoneyWarningNotifier.Figure figure(long cents) {
        return new MoneyWarningNotifier.Figure(true, Money.eur(cents), false);
    }

    private static MoneyWarningNotifier.Forecast forecast(long lowestCents, boolean warns) {
        return new MoneyWarningNotifier.Forecast(true, warns, Money.eur(lowestCents), LocalDate.parse("2026-12-18"), false);
    }

    /** The title as the owner reads it: the header is an RFC 2047 encoded word. */
    private static String title(FakeNtfy.Request request) {
        String header = request.header("Title");
        String base64 = header.substring("=?UTF-8?B?".length(), header.length() - 2);
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private long sentRows() {
        return jdbc.sql("select count(*) from notification_sent").query(Long.class).single();
    }

    private long episodes() {
        return jdbc.sql("select count(*) from notification_episodes").query(Long.class).single();
    }

    private void nextDay() {
        clock.set(clock.instant().plus(Duration.ofDays(1)));
    }

    // ----- a category without a budget that runs well above its usual

    private static MoneyWarningNotifier.HighSpending high(long id, String label, boolean stale) {
        return new MoneyWarningNotifier.HighSpending(id, label, Money.eur(9_000), Money.eur(3_000), stale);
    }

    @Test
    void aCategoryWellAboveItsUsualSendsOneMessageAMonthThatNamesItWithoutAnAmount() {
        facts.high = List.of(high(12, "Going out", false));

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Going out is well above usual");
        assertThat(ntfy.requests().getFirst().body()).isEqualTo("You spent clearly more on it this month than you usually do by this day.");
        assertThat(jdbc.sql("select kind || ' ' || subject from notification_sent").query(String.class).single()).isEqualTo("spending_high spending_high:12:2026-11");
        facts.month = YearMonth.of(2026, 12);

        notifier.check();

        assertThat(ntfy.requests()).as("a new month is a new event").hasSize(2);
    }

    @Test
    void theMessageAddsWhatWasSpentOnlyWithTheSwitchOnAndNoStalePart() {
        notifications.save(true, Map.of());
        facts.high = List.of(high(12, "Going out", false), high(13, "Groceries", true));

        notifier.check();

        assertThat(ntfy.requests().get(0).body()).endsWith("So far €90.00, usually €30.00.");
        assertThat(ntfy.requests().get(1).body()).doesNotContain("€").contains(STALE_SENTENCE);
    }

    // ----- a budget near its limit (issue #438)

    private static MoneyWarningNotifier.NearBudget near(long id, String label, long leftCents) {
        return new MoneyWarningNotifier.NearBudget(id, label, Money.eur(leftCents), Money.eur(100000), false);
    }

    @Test
    void aBudgetNearItsLimitSendsOneMessageNamingTheCategoryAndNoAmountOncePerMonth() {
        facts.near = List.of(near(12, "Going out", 123456));

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Budget Going out is close to its limit");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("1,234.56");
        assertThat(jdbc.sql("select kind || ' ' || subject from notification_sent").query(String.class).single()).isEqualTo("budget_near budget_near:12:2026-11");
        facts.month = YearMonth.of(2026, 12);

        notifier.check();

        assertThat(ntfy.requests()).as("a new month is a new event").hasSize(2);
    }

    @Test
    void aBudgetThatIsNearAndLaterPassedSendsBothMessagesAndEachOnlyOnce() {
        facts.near = List.of(near(12, "Going out", 5000));
        notifier.check();
        nextDay();
        facts.near = List.of();
        facts.budgets = List.of(passed(12, "Going out", 1));

        notifier.check();
        notifier.check();

        assertThat(ntfy.requests()).extracting(MoneyWarningNotifierTest::title).containsExactly("Budget Going out is close to its limit",
                "Budget Going out passed its limit");
    }

    @Test
    void theNearMessageAddsWhatIsLeftAndTheLimitOnlyWithTheSwitchOnAndNoStalePart() {
        notifications.save(true, Map.of());
        facts.near = List.of(near(12, "Going out", 5000), new MoneyWarningNotifier.NearBudget(13, "Groceries", Money.eur(5000), Money.eur(100000), true));

        notifier.check();

        assertThat(ntfy.requests().get(0).body()).contains("There is €50.00 left of the limit of €1,000.00.").doesNotContain("out of date");
        assertThat(ntfy.requests().get(1).body()).doesNotContain("€").contains(STALE_SENTENCE);
    }

    @Test
    void theNearKindCanBeSwitchedOffOnItsOwnAndAFailedSendIsTriedAgainTheNextDay() {
        facts.near = List.of(near(12, "Going out", 5000));
        facts.budgets = List.of(passed(13, "Groceries", 1));
        notifications.save(false, Map.of(NotificationKind.BUDGET_NEAR, false));

        notifier.check();

        assertThat(ntfy.requests()).extracting(MoneyWarningNotifierTest::title).containsExactly("Budget Groceries passed its limit");
        notifications.save(false, Map.of(NotificationKind.BUDGET_NEAR, true));
        ntfy.answer(500);
        notifier.check();
        assertThat(sentRows()).isEqualTo(1);
        ntfy.answer(200);
        nextDay();

        notifier.check();

        assertThat(sentRows()).isEqualTo(2);
    }

    // ----- a budget passed its limit

    @Test
    void aBudgetThatPassedItsLimitSendsOneMessageNamingTheCategoryAndNoAmount() {
        facts.budgets = List.of(passed(12, "Going out", 1));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(title(request)).isEqualTo("Budget Going out passed its limit");
        assertThat(request.body()).doesNotContain("€").doesNotContain("0.01");
        assertThat(jdbc.sql("select kind || ' ' || subject from notification_sent").query(String.class).single()).isEqualTo("budget_passed budget:12:2026-11");
    }

    @Test
    void theSameBudgetIsNotSentAgainInTheMonthButIsSentAgainInTheNextMonth() {
        facts.budgets = List.of(passed(12, "Going out", 1));
        notifier.check();
        nextDay();
        notifier.check();
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);

        facts.month = YearMonth.of(2026, 12);
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("budget:12:2026-11", "budget:12:2026-12");
    }

    @Test
    void twoBudgetsPassedInOneMonthSendTwoMessagesWithDifferentSubjects() {
        facts.budgets = List.of(passed(12, "Going out", 1), passed(13, "Groceries", 500));

        notifier.check();

        assertThat(ntfy.requests()).extracting(MoneyWarningNotifierTest::title).containsExactly("Budget Going out passed its limit",
                "Budget Groceries passed its limit");
        assertThat(sentRows()).isEqualTo(2);
    }

    @Test
    void theAmountItIsOverByIsSentOnlyWhenTheOwnerAllowsAmounts() {
        facts.budgets = List.of(passed(12, "Going out", 123456));
        notifier.check();
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("1,234.56");

        notifications.save(true, Map.of());
        facts.budgets = List.of(passed(13, "Groceries", 123456));
        notifier.check();

        assertThat(ntfy.requests().getLast().body()).contains("It is over by €1,234.56.");
    }

    // ----- private free to spend

    @Test
    void aFigureBelowZeroSendsOneMessageAndTheNextDayWhileStillBelowSendsNothing() {
        facts.figure = figure(-1);

        notifier.check();
        nextDay();
        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Private free to spend is below zero");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€");
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("free_to_spend:" + NOW);
        assertThat(episodes()).isEqualTo(1);
    }

    @Test
    void afterTheFigureIsBackAboveANewDropSendsAgainWithANewSubject() {
        facts.figure = figure(-1);
        notifier.check();
        nextDay();
        facts.figure = figure(5000);
        notifier.check();
        assertThat(episodes()).as("the episode ends when the figure is back above").isZero();
        nextDay();
        facts.figure = figure(-200);

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("free_to_spend:" + NOW, "free_to_spend:" + NOW.plus(Duration.ofDays(2)));
    }

    @Test
    void aFigureAtZeroOrAboveWithNoThresholdSendsNothing() {
        facts.figure = figure(0);
        notifier.check();
        facts.figure = figure(1);
        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        assertThat(episodes()).isZero();
    }

    @Test
    void withAThresholdOf100TheFigure99_99SendsAndTheFigure100_00DoesNot() {
        notifications.save(false, 10000L, Map.of());
        facts.figure = figure(10000);
        notifier.check();
        assertThat(ntfy.requests()).isEmpty();

        facts.figure = figure(9999);
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Private free to spend is below your threshold");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("100.00").doesNotContain("99.99");
    }

    @Test
    void theFigureIsAddedOnlyWhenTheOwnerAllowsAmounts() {
        notifications.save(true, Map.of());
        facts.figure = figure(-5000);

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("It is -€50.00.");
    }

    @Test
    void aHiddenFigureSendsNothingAndKeepsAnOpenEpisodeOpen() {
        facts.figure = figure(-1);
        notifier.check();
        assertThat(episodes()).isEqualTo(1);
        nextDay();
        facts.figure = new MoneyWarningNotifier.Figure(false, null, false);

        notifier.check();
        nextDay();
        facts.figure = figure(-300);
        notifier.check();

        assertThat(ntfy.requests()).as("the hidden day sent nothing, and the same episode is not announced again").hasSize(1);
        assertThat(episodes()).isEqualTo(1);
    }

    // ----- business available (issue #439)

    private static MoneyWarningNotifier.Figure business(long cents) {
        return new MoneyWarningNotifier.Figure(true, Money.eur(cents), false);
    }

    @Test
    void businessAvailableBelowZeroSendsOneMessageAndTheNextDayWhileStillBelowSendsNothing() {
        facts.business = business(-1);

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Business available is below zero");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("Private");
        assertThat(ntfy.requests().getFirst().header("Click")).isNull();
        assertThat(jdbc.sql("select kind || ' ' || subject from notification_sent").query(String.class).single()).isEqualTo("business_available_low business_available:" + NOW);
        assertThat(episodes()).isEqualTo(1);
    }

    @Test
    void afterBusinessAvailableIsBackAboveANewDropSendsAgainAndItsEpisodeIsNotThePrivateOne() {
        facts.figure = figure(-1);
        facts.business = business(-1);
        notifier.check();
        assertThat(ntfy.requests()).hasSize(2);
        assertThat(episodes()).isEqualTo(2);
        nextDay();
        facts.business = business(5000);
        notifier.check();
        assertThat(episodes()).as("only the business episode ended").isEqualTo(1);
        nextDay();
        facts.business = business(-200);

        notifier.check();

        assertThat(ntfy.requests()).hasSize(3);
        assertThat(jdbc.sql("select subject from notification_sent where kind = 'business_available_low' order by id").query(String.class).list())
                .containsExactly("business_available:" + NOW, "business_available:" + NOW.plus(Duration.ofDays(2)));
    }

    @Test
    void businessAvailableUsesItsOwnThresholdNotThePrivateOne() {
        notifications.save(false, 100000L, 10000L, null, null, Map.of());
        facts.figure = figure(5000);
        facts.business = business(10000);
        notifier.check();
        assertThat(ntfy.requests()).extracting(MoneyWarningNotifierTest::title).containsExactly("Private free to spend is below your threshold");

        facts.business = business(9999);
        notifier.check();

        assertThat(ntfy.requests()).extracting(MoneyWarningNotifierTest::title).containsExactly("Private free to spend is below your threshold",
                "Business available is below your threshold");
        assertThat(ntfy.requests().getLast().body()).doesNotContain("100.00").doesNotContain("99.99");
    }

    @Test
    void businessAvailableAtZeroOrAboveWithNoThresholdAndAHiddenOneSendNothingAndAHiddenOneKeepsItsEpisode() {
        facts.business = business(0);
        notifier.check();
        facts.business = business(1);
        notifier.check();
        assertThat(ntfy.requests()).isEmpty();
        facts.business = business(-1);
        notifier.check();
        nextDay();
        facts.business = new MoneyWarningNotifier.Figure(false, null, false);
        notifier.check();
        nextDay();
        facts.business = business(-300);
        notifier.check();

        assertThat(ntfy.requests()).as("the hidden day changed nothing and the same episode is not announced again").hasSize(1);
        assertThat(episodes()).isEqualTo(1);
    }

    @Test
    void theBusinessFigureIsAddedOnlyWithAmountsOnAndNeverWhenStaleAndTheKindHasItsOwnSwitch() {
        notifications.save(true, Map.of());
        facts.business = business(-5000);
        notifier.check();
        assertThat(ntfy.requests().getFirst().body()).contains("It is -€50.00.");

        facts.business = new MoneyWarningNotifier.Figure(true, Money.eur(-5000), true);
        notifications.save(true, Map.of(NotificationKind.BUSINESS_AVAILABLE_LOW, false));
        notifier.check();
        assertThat(ntfy.requests()).as("switched off").hasSize(1);
        notifications.save(true, Map.of(NotificationKind.BUSINESS_AVAILABLE_LOW, true));
        facts.business = new MoneyWarningNotifier.Figure(true, Money.eur(-5000), true);
        nextDay();
        notifier.check();
        assertThat(ntfy.requests()).as("the episode is the same, so the same subject is already sent").hasSize(1);
    }

    @Test
    void aStaleBusinessFigureSendsNoAmountEvenWithAmountsOnAndSaysItMayBeOutOfDate() {
        notifications.save(true, Map.of());
        facts.business = new MoneyWarningNotifier.Figure(true, Money.eur(-123456), true);

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("1,234.56").contains(STALE_SENTENCE);
    }

    // ----- the forecast

    @Test
    void theForecastSendsExactlyWhenTheOverviewWarnsAndOnceUntilItIsBackAbove() {
        facts.forecast = forecast(-100, true);
        notifier.check();
        nextDay();
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("The forecast goes below zero");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("2026");
        nextDay();
        facts.forecast = forecast(50000, false);
        notifier.check();
        assertThat(episodes()).isZero();
        nextDay();
        facts.forecast = forecast(2500, true);

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(title(ntfy.requests().getLast())).isEqualTo("The forecast goes below the warning line");
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("forecast:" + NOW, "forecast:" + NOW.plus(Duration.ofDays(3)));
    }

    @Test
    void theNotifierTrustsTheOverviewsDecisionAndNeverDecidesAgain() {
        facts.forecast = forecast(-100, false);

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void theLowestPointAndItsDateAreSentOnlyWhenTheOwnerAllowsAmounts() {
        notifications.save(true, Map.of());
        facts.forecast = forecast(-5000, true);

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("The lowest point is -€50.00 on 2026-12-18.");
    }

    @Test
    void aHiddenForecastSendsNothingAndKeepsItsEpisode() {
        facts.forecast = forecast(-100, true);
        notifier.check();
        nextDay();
        facts.forecast = new MoneyWarningNotifier.Forecast(false, false, null, null, false);

        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(episodes()).isEqualTo(1);
    }

    // ----- a failed send, the switches, no channel

    @Test
    void aFailedSendStoresNoSentEventKeepsTheEpisodeAndTheNextCheckTriesTheSameSubject() {
        facts.figure = figure(-1);
        facts.budgets = List.of(passed(12, "Going out", 1));
        ntfy.answer(500);

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(sentRows()).isZero();
        assertThat(episodes()).isEqualTo(1);
        ntfy.answer(200);
        nextDay();

        notifier.check();

        assertThat(sentRows()).isEqualTo(2);
        assertThat(jdbc.sql("select subject from notification_sent where kind = 'free_to_spend_low'").query(String.class).single())
                .as("the subject of the first try, not of the new day").isEqualTo("free_to_spend:" + NOW);
    }

    @Test
    void eachKindSwitchedOffSendsNothing() {
        facts.budgets = List.of(passed(12, "Going out", 1));
        facts.figure = figure(-1);
        facts.forecast = forecast(-1, true);
        notifications.save(false, Map.of(NotificationKind.BUDGET_PASSED, false, NotificationKind.FREE_TO_SPEND_LOW, false,
                NotificationKind.FORECAST_LOW, false));

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        notifications.save(false, Map.of(NotificationKind.BUDGET_PASSED, true, NotificationKind.FREE_TO_SPEND_LOW, false,
                NotificationKind.FORECAST_LOW, false));
        notifier.check();
        assertThat(ntfy.requests()).extracting(MoneyWarningNotifierTest::title).containsExactly("Budget Going out passed its limit");
    }

    @Test
    void withoutAChannelNothingIsReadAndNothingIsSent() {
        build("");
        facts.budgets = List.of(passed(12, "Going out", 1));
        facts.figure = figure(-1);

        notifier.check();

        assertThat(facts.reads).isZero();
        assertThat(ntfy.requests()).isEmpty();
        assertThat(episodes()).isZero();
    }

    @Test
    void aStepThatFailsDoesNotStopTheOthersAndLogsOnlyTheStepAndTheClassOfTheFailure() {
        facts.budgetsFail = true;
        facts.figure = figure(-1);
        LogCapture log = LogCapture.open();
        try (log) {
            notifier.check();
        }

        assertThat(ntfy.requests()).as("the free-to-spend message still went out").hasSize(1);
        String lines = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(lines).contains("IllegalStateException").contains("budgets");
        assertThat(lines).doesNotContain("Going out").doesNotContain("Corner Grocery").doesNotContain("1,234.56").doesNotContain("NL51XMPL0000000001")
                .doesNotContain("free_to_spend:").doesNotContain("budget:12");
    }

    // ----- a figure with a stale part carries no amount (issue #463, hard rule 9)

    private static final String STALE_SENTENCE = "Some of the numbers behind this may be out of date; open the app to check.";

    @Test
    void aPassedBudgetWithAStalePartSendsNoAmountEvenWithAmountsOnAndSaysSo() {
        notifications.save(true, Map.of());
        facts.budgets = List.of(new MoneyWarningNotifier.PassedBudget(12, "Going out", Money.eur(123456), true));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Budget Going out passed its limit");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("1,234.56").contains(STALE_SENTENCE);
    }

    @Test
    void aPassedBudgetWithEveryPartFreshStillSendsTheAmountWithAmountsOn() {
        notifications.save(true, Map.of());
        facts.budgets = List.of(passed(12, "Going out", 123456));

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("It is over by €1,234.56.").doesNotContain("out of date");
    }

    @Test
    void aStaleFreeToSpendFigureSendsNoAmountEvenWithAmountsOn() {
        notifications.save(true, Map.of());
        facts.figure = new MoneyWarningNotifier.Figure(true, Money.eur(-123456), true);

        notifier.check();

        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Private free to spend is below zero");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("1,234.56").contains(STALE_SENTENCE);
    }

    @Test
    void aFreshFreeToSpendFigureStillSendsTheAmountWithAmountsOn() {
        notifications.save(true, Map.of());
        facts.figure = figure(-123456);

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("It is -€1,234.56.").doesNotContain("out of date");
    }

    @Test
    void aStaleForecastSendsNeitherTheLowestPointNorItsDateEvenWithAmountsOn() {
        notifications.save(true, Map.of());
        facts.forecast = new MoneyWarningNotifier.Forecast(true, true, Money.eur(-123456), LocalDate.parse("2026-12-18"), true);

        notifier.check();

        assertThat(title(ntfy.requests().getFirst())).isEqualTo("The forecast goes below zero");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("1,234.56").doesNotContain("2026-12-18").contains(STALE_SENTENCE);
    }

    @Test
    void withAmountsOffTheStaleSentenceIsAddedOnlyWhenStale() {
        facts.budgets = List.of(passed(12, "Going out", 1), new MoneyWarningNotifier.PassedBudget(13, "Groceries", Money.eur(1), true));

        notifier.check();

        assertThat(ntfy.requests().get(0).body()).doesNotContain("€").doesNotContain("out of date");
        assertThat(ntfy.requests().get(1).body()).doesNotContain("€").contains(STALE_SENTENCE);
    }

    @Test
    void aFigureTurningFreshLaterDoesNotSendTheWarningAgain() {
        facts.figure = new MoneyWarningNotifier.Figure(true, Money.eur(-1), true);
        notifier.check();
        nextDay();
        facts.figure = figure(-1);

        notifier.check();

        assertThat(ntfy.requests()).as("same episode, same subject").hasSize(1);
        assertThat(sentRows()).isEqualTo(1);
    }
}
