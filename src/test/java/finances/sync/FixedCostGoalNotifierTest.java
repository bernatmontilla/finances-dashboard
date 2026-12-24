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
 * The fixed-cost and goal notifications (issue #321): which fact sends what, once, with the owner's switches, on a real migrated SQLite file and a fake
 * ntfy on this machine. The facts are handed in, so every case is exact. Fictional data only.
 */
class FixedCostGoalNotifierTest {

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
    FixedCostGoalNotifier notifier;

    /** The facts a test sets; a step can be made to fail. */
    static final class FakeFacts implements FixedCostGoalNotifier.Facts {
        List<FixedCostGoalNotifier.PriceChange> prices = List.of();
        List<FixedCostGoalNotifier.MissingCharge> missing = List.of();
        List<FixedCostGoalNotifier.Found> found = List.of();
        List<FixedCostGoalNotifier.Goal> goals = List.of();
        List<FixedCostGoalNotifier.PastDateGoal> pastDates = List.of();
        boolean goalsFail;
        int reads;

        @Override
        public List<FixedCostGoalNotifier.PriceChange> priceChanges() {
            reads++;
            return prices;
        }

        @Override
        public List<FixedCostGoalNotifier.MissingCharge> missingCharges() {
            reads++;
            return missing;
        }

        @Override
        public List<FixedCostGoalNotifier.Found> found() {
            return found;
        }

        @Override
        public List<FixedCostGoalNotifier.Goal> goals() {
            reads++;
            if (goalsFail) {
                throw new IllegalStateException("Holiday Everyday current account 1,234.56 NL51XMPL0000000001");
            }
            return goals;
        }

        @Override
        public List<FixedCostGoalNotifier.PastDateGoal> pastDateGoals() {
            reads++;
            return pastDates;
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
        notifier = new FixedCostGoalNotifier(notifications, facts);
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    private static FixedCostGoalNotifier.PriceChange price(long fixedCostId, long transactionId) {
        return new FixedCostGoalNotifier.PriceChange(fixedCostId, transactionId, "Example Gym", "Example Client BV", Money.eur(123456), Money.eur(1000));
    }

    private static FixedCostGoalNotifier.MissingCharge missing(long fixedCostId, YearMonth month) {
        return new FixedCostGoalNotifier.MissingCharge(fixedCostId, month, "Example Gym", "Example Client BV", month.atDay(5), Money.eur(1000));
    }

    private static FixedCostGoalNotifier.Goal goal(long id, FixedCostGoalNotifier.GoalState state) {
        return new FixedCostGoalNotifier.Goal(id, "Holiday", "Example Bank savings", state, state == FixedCostGoalNotifier.GoalState.UNDER_WATER ? Money.eur(5000) : null);
    }

    private static FixedCostGoalNotifier.Goal under(long id) {
        return goal(id, FixedCostGoalNotifier.GoalState.UNDER_WATER);
    }

    private static FixedCostGoalNotifier.Goal covered(long id) {
        return goal(id, FixedCostGoalNotifier.GoalState.COVERED);
    }

    private static FixedCostGoalNotifier.Goal unknown(long id) {
        return goal(id, FixedCostGoalNotifier.GoalState.UNKNOWN);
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

    private long goalEpisodes() {
        return jdbc.sql("select count(*) from notification_goal_episodes").query(Long.class).single();
    }

    private List<String> subjects() {
        return jdbc.sql("select subject from notification_sent order by id").query(String.class).list();
    }

    private void nextDay() {
        clock.set(clock.instant().plus(Duration.ofDays(1)));
    }

    // ----- a fixed cost changed price

    @Test
    void aPriceChangeSendsOneMessageWithoutNameOrAmountAndTheNextDaySendsNothing() {
        facts.prices = List.of(price(3, 77));

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(title(request)).isEqualTo("A fixed cost changed price");
        assertThat(request.body()).doesNotContain("Example Gym").doesNotContain("€").doesNotContain("1,234.56");
        assertThat(subjects()).containsExactly("fixed_cost_price:3:77");
    }

    @Test
    void aNewDifferingChargeOfTheSameFixedCostIsANewEvent() {
        facts.prices = List.of(price(3, 77));
        notifier.check();
        facts.prices = List.of(price(3, 78));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(subjects()).containsExactly("fixed_cost_price:3:77", "fixed_cost_price:3:78");
    }

    @Test
    void aFlagThatIsGoneBecauseTheOwnerKeptThePriceSendsNothing() {
        facts.prices = List.of();

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void thePriceMessageAddsTheNameAndTheAmountsOnlyWhenTheOwnerAllowsIt() {
        notifications.save(true, Map.of());
        facts.prices = List.of(price(3, 77));

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("Example Gym was charged €1,234.56; you stored €10.00. The charge is from Example Client BV.");
    }

    @Test
    void theCounterpartyIsNeverInThePriceMessageWithTheSwitchOffOrWhenItIsAnIbanOrMissing() {
        facts.prices = List.of(price(3, 77), new FixedCostGoalNotifier.PriceChange(4, 78, "Example Gym", "NL10SHOP0000000101", Money.eur(123456), Money.eur(1000)),
                new FixedCostGoalNotifier.PriceChange(5, 79, "Example Gym", null, Money.eur(123456), Money.eur(1000)));
        notifier.check();
        assertThat(ntfy.requests()).hasSize(3);
        assertThat(ntfy.requests()).allSatisfy(request -> assertThat(request.body()).doesNotContain("Example Client BV").doesNotContain("NL10SHOP"));
        int before = ntfy.requests().size();
        notifications.save(true, Map.of());
        facts.prices = List.of(new FixedCostGoalNotifier.PriceChange(4, 80, "Example Gym", "NL10SHOP0000000101", Money.eur(123456), Money.eur(1000)),
                new FixedCostGoalNotifier.PriceChange(5, 81, "Example Gym", " ", Money.eur(123456), Money.eur(1000)));

        notifier.check();

        assertThat(ntfy.requests()).as("an IBAN-shaped counterparty is left out, not the whole message").hasSize(before + 2);
        assertThat(ntfy.requests().subList(before, before + 2)).allSatisfy(request -> assertThat(request.body()).doesNotContain("NL10SHOP").doesNotContain("charge is from")
                .contains("Example Gym was charged €1,234.56; you stored €10.00."));
    }

    // ----- repeating spending that may be a new fixed cost

    private static FixedCostGoalNotifier.Found found(long id, String name) {
        return new FixedCostGoalNotifier.Found(id, name, Money.eur(12_000));
    }

    @Test
    void newProposalsAreOneMessageWithoutNameOrAmountAndAreToldOnce() {
        facts.found = List.of(found(4, "Example Gym"), found(9, "Example Telecom"));

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(title(request)).isEqualTo("New repeating spending was found, 2 times");
        assertThat(request.body()).isEqualTo("It may be a subscription or another fixed cost. Say in the app whether it is one.");
        assertThat(subjects()).containsExactly("fixed_cost_found:9");
    }

    @Test
    void onlyAProposalNewerThanTheNewestToldIsANewEventAlsoWhenThatOneIsGone() {
        facts.found = List.of(found(4, "Example Gym"), found(9, "Example Telecom"));
        notifier.check();
        facts.found = List.of(found(4, "Example Gym")); // the newest one was rejected
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);

        facts.found = List.of(found(4, "Example Gym"), found(10, "Example Insurance"));
        notifier.check();

        assertThat(ntfy.requests()).extracting(FixedCostGoalNotifierTest::title).last().isEqualTo("New repeating spending was found");
        assertThat(subjects()).containsExactly("fixed_cost_found:9", "fixed_cost_found:10");
    }

    @Test
    void aFoundProposalThatCouldNotBeSentIsTriedAgain() {
        facts.found = List.of(found(4, "Example Gym"));
        build("http://127.0.0.1:1/closed");
        notifier.check();
        assertThat(sentRows()).isZero();
        build(ntfy.url());

        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
    }

    @Test
    void theFoundMessageAddsTheNewestNamesAndTheirCostAYearOnlyWhenTheOwnerAllowsIt() {
        notifications.save(true, Map.of());
        facts.found = List.of(found(4, "Example Gym"), found(5, "NL10SHOP0000000101"), found(6, null), found(9, "Example Telecom"));

        notifier.check();

        assertThat(ntfy.requests().getFirst().body())
                .endsWith("whether it is one. Example Telecom: €120.00 a year. One is €120.00 a year. One is €120.00 a year.");
    }

    // ----- a fixed cost did not arrive

    @Test
    void aMissingChargeSendsOneMessagePerFixedCostAndMonth() {
        facts.missing = List.of(missing(3, YearMonth.of(2026, 11)));

        notifier.check();
        nextDay();
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("A fixed cost did not arrive");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("Example Gym").doesNotContain("€").doesNotContain("2026");

        facts.missing = List.of(missing(3, YearMonth.of(2026, 12)), missing(4, YearMonth.of(2026, 11)));
        notifier.check();

        assertThat(subjects()).containsExactly("fixed_cost_missing:3:2026-11", "fixed_cost_missing:3:2026-12", "fixed_cost_missing:4:2026-11");
    }

    @Test
    void theMissingMessageAddsTheNameTheDateAndTheStoredAmountOnlyWhenTheOwnerAllowsIt() {
        notifications.save(true, Map.of());
        facts.missing = List.of(missing(3, YearMonth.of(2026, 11)));

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("Example Gym was expected on 2026-11-05; you stored €10.00. It is expected from Example Client BV.");
    }

    // ----- a goal under water

    @Test
    void aGoalUnderWaterSendsOneMessageNamingTheGoalAndNoAmountAndTheNextDaySendsNothing() {
        facts.goals = List.of(under(5));

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Savings goal Holiday is under water");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("50.00");
        assertThat(subjects()).containsExactly("goal_under_water:5:" + NOW);
        assertThat(goalEpisodes()).isEqualTo(1);
    }

    @Test
    void whenTheBalanceIsBackTheEpisodeEndsAndALaterDropSendsAgainWithANewSubject() {
        facts.goals = List.of(under(5));
        notifier.check();
        nextDay();
        facts.goals = List.of(covered(5));
        notifier.check();
        assertThat(goalEpisodes()).isZero();
        nextDay();
        facts.goals = List.of(under(5));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(subjects()).containsExactly("goal_under_water:5:" + NOW, "goal_under_water:5:" + NOW.plus(Duration.ofDays(2)));
    }

    @Test
    void aGoalWhoseStateIsUnknownSendsNothingAndDoesNotEndAnOpenEpisode() {
        facts.goals = List.of(unknown(5));
        notifier.check();
        assertThat(ntfy.requests()).isEmpty();
        assertThat(goalEpisodes()).isZero();

        facts.goals = List.of(under(5));
        notifier.check();
        nextDay();
        facts.goals = List.of(unknown(5));
        notifier.check();
        nextDay();
        facts.goals = List.of(under(5));
        notifier.check();

        assertThat(ntfy.requests()).as("the same episode is not announced again").hasSize(1);
        assertThat(goalEpisodes()).isEqualTo(1);
    }

    @Test
    void aGoalThatWasReachedOrRemovedLosesItsEpisodeSoAReopenedOneSendsAgain() {
        facts.goals = List.of(under(5), under(6));
        notifier.check();
        assertThat(goalEpisodes()).isEqualTo(2);
        nextDay();
        facts.goals = List.of(under(6));

        notifier.check();

        assertThat(goalEpisodes()).isEqualTo(1);
        assertThat(jdbc.sql("select goal_id from notification_goal_episodes").query(Long.class).single()).isEqualTo(6L);
        nextDay();
        facts.goals = List.of(under(5), under(6));
        notifier.check();
        assertThat(ntfy.requests()).hasSize(3);
    }

    @Test
    void theShortfallIsAddedOnlyWhenTheOwnerAllowsAmounts() {
        notifications.save(true, Map.of());
        facts.goals = List.of(under(5));

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("It is short by €50.00. The account is Example Bank savings.");
    }

    @Test
    void theAccountNameIsInTheGoalMessagesOnlyWithTheSwitchOnAndNeverWhenItIsAnIban() {
        facts.goals = List.of(under(5));
        facts.pastDates = List.of(pastDate(6, "2026-11-20"));
        notifier.check();
        assertThat(ntfy.requests()).hasSize(2);
        assertThat(ntfy.requests()).allSatisfy(request -> assertThat(request.body()).doesNotContain("Example Bank savings"));
        int before = ntfy.requests().size();
        notifications.save(true, Map.of());
        facts.goals = List.of(new FixedCostGoalNotifier.Goal(7, "Holiday", "NL24XMPL0000000002", FixedCostGoalNotifier.GoalState.UNDER_WATER, Money.eur(5000)));
        facts.pastDates = List.of(pastDate(8, "2026-11-20"), new FixedCostGoalNotifier.PastDateGoal(9, "Holiday", "NL24XMPL0000000002", Money.eur(123456),
                LocalDate.parse("2026-11-20")));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(before + 3);
        assertThat(ntfy.requests().subList(before, before + 3).stream().map(FakeNtfy.Request::body)).anySatisfy(body -> assertThat(body).contains("The target was €1,234.56, due on 2026-11-20. The account is Example Bank savings."))
                .noneSatisfy(body -> assertThat(body).contains("NL24XMPL"));
    }

    @Test
    void twoGoalsUnderWaterSendTwoMessages() {
        facts.goals = List.of(under(5), under(6));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(sentRows()).isEqualTo(2);
    }

    // ----- a goal past its target date (issue #458)

    private static FixedCostGoalNotifier.PastDateGoal pastDate(long id, String date) {
        return new FixedCostGoalNotifier.PastDateGoal(id, "Holiday", "Example Bank savings", Money.eur(123456), LocalDate.parse(date));
    }

    @Test
    void aGoalPastItsDateSendsOneMessageNamingTheGoalAndNoAmountOrDateAndTheNextDaySendsNothing() {
        facts.pastDates = List.of(pastDate(5, "2026-11-20"));

        notifier.check();
        nextDay();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("Savings goal Holiday is past its target date");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("€").doesNotContain("1,234.56").doesNotContain("2026");
        assertThat(subjects()).containsExactly("goal_past_date:5:2026-11-20");
    }

    @Test
    void aGoalMovedToALaterDateThatThenPassesIsANewEventAndTwoGoalsSendTwoMessages() {
        facts.pastDates = List.of(pastDate(5, "2026-11-20"), pastDate(6, "2026-11-20"));
        notifier.check();
        facts.pastDates = List.of(pastDate(5, "2026-12-31"), pastDate(6, "2026-11-20"));

        notifier.check();

        assertThat(subjects()).containsExactly("goal_past_date:5:2026-11-20", "goal_past_date:6:2026-11-20", "goal_past_date:5:2026-12-31");
    }

    @Test
    void thePastDateMessageAddsTheTargetAndTheDateOnlyWhenTheOwnerAllowsIt() {
        notifications.save(true, Map.of());
        facts.pastDates = List.of(pastDate(5, "2026-11-20"));

        notifier.check();

        assertThat(ntfy.requests().getFirst().body()).contains("The target was €1,234.56, due on 2026-11-20.");
    }

    @Test
    void thePastDateKindCanBeSwitchedOffAndAFailedSendIsTriedAgainTheNextDay() {
        facts.pastDates = List.of(pastDate(5, "2026-11-20"));
        notifications.save(false, Map.of(NotificationKind.GOAL_PAST_DATE, false));
        notifier.check();
        assertThat(ntfy.requests()).isEmpty();
        notifications.save(false, Map.of(NotificationKind.GOAL_PAST_DATE, true));
        ntfy.answer(500);
        notifier.check();
        assertThat(sentRows()).isZero();
        ntfy.answer(200);
        nextDay();

        notifier.check();

        assertThat(subjects()).containsExactly("goal_past_date:5:2026-11-20");
    }

    // ----- a failed send, the switches, no channel

    @Test
    void aFailedSendStoresNoSentEventKeepsTheGoalEpisodeAndTheNextCheckTriesTheSameSubject() {
        facts.goals = List.of(under(5));
        facts.prices = List.of(price(3, 77));
        ntfy.answer(500);

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(sentRows()).isZero();
        assertThat(goalEpisodes()).isEqualTo(1);
        ntfy.answer(200);
        nextDay();

        notifier.check();

        assertThat(sentRows()).isEqualTo(2);
        assertThat(jdbc.sql("select subject from notification_sent where kind = 'goal_under_water'").query(String.class).single())
                .as("the subject of the first try, not of the new day").isEqualTo("goal_under_water:5:" + NOW);
    }

    @Test
    void eachKindSwitchedOffSendsNothingAndTheOthersStillSend() {
        facts.prices = List.of(price(3, 77));
        facts.missing = List.of(missing(3, YearMonth.of(2026, 11)));
        facts.goals = List.of(under(5));
        notifications.save(false, Map.of(NotificationKind.FIXED_COST_PRICE_CHANGED, false, NotificationKind.FIXED_COST_MISSING, false,
                NotificationKind.GOAL_UNDER_WATER, false));

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        notifications.save(false, Map.of(NotificationKind.FIXED_COST_PRICE_CHANGED, true, NotificationKind.FIXED_COST_MISSING, false,
                NotificationKind.GOAL_UNDER_WATER, true));
        notifier.check();
        assertThat(ntfy.requests()).extracting(FixedCostGoalNotifierTest::title).containsExactly("A fixed cost changed price",
                "Savings goal Holiday is under water");
    }

    @Test
    void withoutAChannelNothingIsReadAndNothingIsSent() {
        build("");
        facts.prices = List.of(price(3, 77));
        facts.missing = List.of(missing(3, YearMonth.of(2026, 11)));
        facts.goals = List.of(under(5));

        notifier.check();

        assertThat(facts.reads).isZero();
        assertThat(ntfy.requests()).isEmpty();
        assertThat(goalEpisodes()).isZero();
    }

    @Test
    void aStepThatFailsDoesNotStopTheOthersAndLogsOnlyTheStepAndTheClassOfTheFailure() {
        facts.goalsFail = true;
        facts.prices = List.of(price(3, 77));
        facts.missing = List.of(missing(3, YearMonth.of(2026, 11)));
        LogCapture log = LogCapture.open();
        try (log) {
            notifier.check();
        }

        assertThat(ntfy.requests()).as("the two fixed-cost messages still went out").hasSize(2);
        String lines = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(lines).contains("IllegalStateException").contains("goals");
        assertThat(lines).doesNotContain("Holiday").doesNotContain("Everyday current account").doesNotContain("1,234.56").doesNotContain("NL51XMPL0000000001")
                .doesNotContain("fixed_cost_price:").doesNotContain("goal_under_water:");
    }

    @Test
    void theDateTypeIsNotUsedForTheSubjectOfAMissingChargeButItsMonth() {
        facts.missing = List.of(new FixedCostGoalNotifier.MissingCharge(3, YearMonth.of(2026, 11), "Example Gym", null, LocalDate.parse("2026-11-05"), Money.eur(1000)));

        notifier.check();

        assertThat(subjects()).containsExactly("fixed_cost_missing:3:2026-11");
    }
}
