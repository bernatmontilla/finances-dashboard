package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.data.DataFolder;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * The data-problem notifications (issue #319): which event sends what, once, with the owner's switches, on a real migrated SQLite file and a
 * fake ntfy on this machine. The facts are handed in, so every case is exact. The streak rule is tested without anything else. Fictional data only.
 */
class DataProblemNotifierTest {

    private static final ZoneId AMSTERDAM = ZoneId.of("Europe/Amsterdam");
    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");

    @TempDir
    Path folder;

    DataFolder dataFolder;
    JdbcClient jdbc;
    DataSourceTransactionManager manager;
    FakeNtfy ntfy;
    FakeFacts facts;
    NotificationService notifications;
    DataProblemNotifier notifier;
    Clock clock = Clock.fixed(NOW, AMSTERDAM);

    /** The facts a test sets; a step can be made to fail. */
    static final class FakeFacts implements DataProblemNotifier.Facts {
        List<DataProblemNotifier.ConsentFact> consents = List.of();
        List<DataProblemNotifier.BankFact> banks = List.of();
        List<DataProblemNotifier.Attempt> afterTax = List.of();
        List<DataProblemNotifier.Attempt> privateExpenses = List.of();
        List<DataProblemNotifier.Attempt> businessFixedCosts = List.of();
        boolean consentsFail;

        @Override
        public List<DataProblemNotifier.ConsentFact> expiringConsents(int days) {
            if (consentsFail) {
                throw new IllegalStateException("Everyday current account NL51XMPL0000000001");
            }
            return consents;
        }

        @Override
        public List<DataProblemNotifier.BankFact> bankAccounts() {
            return banks;
        }

        @Override
        public List<DataProblemNotifier.Attempt> afterTax() {
            return afterTax;
        }

        @Override
        public List<DataProblemNotifier.Attempt> privateExpenses() {
            return privateExpenses;
        }

        @Override
        public List<DataProblemNotifier.Attempt> businessFixedCosts() {
            return businessFixedCosts;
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
        notifier = new DataProblemNotifier(notifications, facts, clock);
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    private static DataProblemNotifier.Attempt ok(String instant) {
        return new DataProblemNotifier.Attempt(Instant.parse(instant), true);
    }

    private static DataProblemNotifier.Attempt failed(String instant) {
        return new DataProblemNotifier.Attempt(Instant.parse(instant), false);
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

    private void switchOff(NotificationKind kind) {
        notifications.save(false, Map.of(kind, false));
    }

    // ----- the streak rule

    private static Optional<Instant> streak(ZoneId zone, DataProblemNotifier.Attempt... newestFirst) {
        return DataProblemNotifier.streakStart(List.of(newestFirst), zone);
    }

    @Test
    void noAttemptsAllOkAndANewestOkAreNoStreak() {
        assertThat(DataProblemNotifier.streakStart(List.of(), ZoneId.of("UTC"))).isEmpty();
        assertThat(streak(ZoneId.of("UTC"), ok("2026-11-26T04:30:00Z"), ok("2026-11-25T04:30:00Z"))).isEmpty();
        assertThat(streak(ZoneId.of("UTC"), ok("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"), failed("2026-11-24T04:30:00Z"))).isEmpty();
    }

    @Test
    void aSingleFailureOrTwoOnTheSameLocalDayAreNoStreak() {
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T04:30:00Z"))).isEmpty();
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T20:00:00Z"), failed("2026-11-26T04:30:00Z"))).isEmpty();
    }

    @Test
    void failuresOnTwoDatesAreAStreakThatStartsAtTheFirstOfThem() {
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")))
                .contains(Instant.parse("2026-11-25T04:30:00Z"));
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"), failed("2026-11-24T04:30:00Z")))
                .as("the third day still names the first failure").contains(Instant.parse("2026-11-24T04:30:00Z"));
    }

    @Test
    void aSuccessBetweenTwoFailuresEndsTheStreak() {
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T04:30:00Z"), ok("2026-11-25T12:00:00Z"), failed("2026-11-25T04:30:00Z"))).isEmpty();
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T04:30:00Z"), failed("2026-11-25T13:00:00Z"), ok("2026-11-25T12:00:00Z"),
                failed("2026-11-20T04:30:00Z"))).as("the streak is the failures after the success").contains(Instant.parse("2026-11-25T13:00:00Z"));
    }

    @Test
    void daysWithNoAttemptInBetweenDoNotBreakAStreak() {
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-26T04:30:00Z"), failed("2026-11-20T04:30:00Z")))
                .contains(Instant.parse("2026-11-20T04:30:00Z"));
    }

    @Test
    void theDayBoundaryIsTheOwnersZone() {
        // 22:30 UTC and 23:30 UTC are 23:30 and 00:30 in Amsterdam in November: two local dates, one hour apart.
        assertThat(streak(AMSTERDAM, failed("2026-11-25T23:30:00Z"), failed("2026-11-25T22:30:00Z"))).contains(Instant.parse("2026-11-25T22:30:00Z"));
        assertThat(streak(ZoneId.of("UTC"), failed("2026-11-25T23:30:00Z"), failed("2026-11-25T22:30:00Z"))).isEmpty();
    }

    // ----- a consent that ends soon

    private static DataProblemNotifier.ConsentFact consent(long id, String endsOn, long daysLeft) {
        return new DataProblemNotifier.ConsentFact(id, LocalDate.parse(endsOn), daysLeft, List.of("Everyday current account"));
    }

    @Test
    void aConsentEndingSoonSendsOneMessageAndNeverTheSameOneAgain() {
        facts.consents = List.of(consent(7, "2026-12-01", 5));

        notifier.check();
        notifier.check();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(request.body()).startsWith("It ends in 5 days.");
        assertThat(sentRows()).isEqualTo(1);
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("consent:7:2026-12-01");
    }

    @Test
    void aRenewedConsentIsAnnouncedAgainWhenItsOwnEndComesNear() {
        facts.consents = List.of(consent(7, "2026-12-01", 5));
        notifier.check();
        facts.consents = List.of(consent(8, "2027-05-24", 7));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("consent:7:2026-12-01", "consent:8:2027-05-24");
    }

    @Test
    void todayAndTomorrowAreSaidInWords() {
        facts.consents = List.of(consent(1, "2026-11-26", 0), consent(2, "2026-11-27", 1));

        notifier.check();

        assertThat(ntfy.requests()).extracting(FakeNtfy.Request::body).anyMatch(body -> body.startsWith("It ends today."))
                .anyMatch(body -> body.startsWith("It ends tomorrow."));
    }

    @Test
    void theAccountNamesAreSentOnlyWhenTheOwnerAllowsNames() {
        facts.consents = List.of(consent(7, "2026-12-01", 5));
        notifier.check();
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("Everyday current account").doesNotContain("Example Bank");

        notifications.save(true, Map.of());
        facts.consents = List.of(consent(8, "2026-12-02", 6));
        notifier.check();

        assertThat(ntfy.requests().getLast().body()).contains("Everyday current account").doesNotContain("Example Bank");
    }

    // ----- the bank sync

    private static DataProblemNotifier.BankFact bank(long id, DataProblemNotifier.Attempt... newestFirst) {
        return new DataProblemNotifier.BankFact(id, "Everyday current account", List.of(newestFirst));
    }

    @Test
    void aBankAccountThatFailedOnTwoDaysSendsOneMessageAndTheThirdDaySendsNothingMore() {
        facts.banks = List.of(bank(3, failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).contains("bank sync");

        facts.banks = List.of(bank(3, failed("2026-11-27T04:30:00Z"), failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));
        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
        assertThat(jdbc.sql("select subject from notification_sent").query(String.class).single()).isEqualTo("bank:3:2026-11-25T04:30:00Z");
    }

    @Test
    void oneFailureOrFailuresOnOneDayOrAnOkBetweenSendNothing() {
        facts.banks = List.of(bank(1, failed("2026-11-26T04:30:00Z")), bank(2, failed("2026-11-26T20:00:00Z"), failed("2026-11-26T04:30:00Z")),
                bank(3, failed("2026-11-26T04:30:00Z"), ok("2026-11-25T12:00:00Z"), failed("2026-11-25T04:30:00Z")));

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void aStreakThatWasAnnouncedAndEndedAnnouncesTheNextOneToo() {
        facts.banks = List.of(bank(3, failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));
        notifier.check();
        facts.banks = List.of(bank(3, failed("2026-12-02T04:30:00Z"), failed("2026-12-01T04:30:00Z"), ok("2026-11-30T04:30:00Z"),
                failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(jdbc.sql("select subject from notification_sent order by id").query(String.class).list())
                .containsExactly("bank:3:2026-11-25T04:30:00Z", "bank:3:2026-12-01T04:30:00Z");
    }

    @Test
    void twoFailuresAt2330And0030LocalAreTwoDays() {
        facts.banks = List.of(bank(3, failed("2026-11-25T23:30:00Z"), failed("2026-11-25T22:30:00Z")));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(1);
    }

    @Test
    void eachBankAccountHasItsOwnStreakAndItsOwnMessage() {
        facts.banks = List.of(bank(3, failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")),
                bank(4, failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));

        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
    }

    @Test
    void theBankAccountNameIsSentOnlyWhenTheOwnerAllowsNamesAndNeverTheIbanOrABankName() {
        facts.banks = List.of(bank(3, failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));
        notifier.check();
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("Everyday current account");

        notifications.save(true, Map.of());
        facts.banks = List.of(bank(4, failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z")));
        notifier.check();

        assertThat(ntfy.requests().getLast().body()).contains("Everyday current account").doesNotContain("NL51XMPL0000000001").doesNotContain("Example Bank");
    }

    // ----- the two sources

    @Test
    void theAfterTaxSourceFailedOnTwoDaysSendsOneMessageAndAnOkBetweenOrOneDaySendsNothing() {
        facts.afterTax = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        notifier.check();
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).contains("after-tax");

        facts.afterTax = List.of(failed("2026-12-10T04:30:00Z"), ok("2026-12-09T04:30:00Z"), failed("2026-12-08T04:30:00Z"));
        notifier.check();
        facts.afterTax = List.of(failed("2026-12-20T04:30:00Z"));
        notifier.check();
        assertThat(ntfy.requests()).as("an ok between two failures, and one failure alone, send nothing more").hasSize(1);
    }

    @Test
    void thePrivateExpensesSourceFailedOnTwoDaysSendsOneMessageAndAnOkBetweenOrOneDaySendsNothing() {
        facts.privateExpenses = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        notifier.check();
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).contains("private-expenses");

        facts.privateExpenses = List.of(failed("2026-12-10T04:30:00Z"), ok("2026-12-09T04:30:00Z"), failed("2026-12-08T04:30:00Z"));
        notifier.check();
        facts.privateExpenses = List.of(failed("2026-12-20T04:30:00Z"));
        notifier.check();
        assertThat(ntfy.requests()).as("an ok between two failures, and one failure alone, send nothing more").hasSize(1);
    }

    @Test
    void theBusinessFixedCostsSourceFailedOnTwoDaysSendsOneMessageAndAnOkBetweenOrOneDaySendsNothing() {
        facts.businessFixedCosts = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        notifier.check();
        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(title(ntfy.requests().getFirst())).isEqualTo("The business-fixed-costs source failed two days in a row");
        assertThat(ntfy.requests().getFirst().body()).doesNotContain("NL94XMPL").doesNotContain("Example");

        facts.businessFixedCosts = List.of(failed("2026-12-10T04:30:00Z"), ok("2026-12-09T04:30:00Z"), failed("2026-12-08T04:30:00Z"));
        notifier.check();
        facts.businessFixedCosts = List.of(failed("2026-12-20T04:30:00Z"));
        notifier.check();
        assertThat(ntfy.requests()).as("an ok between two failures, and one failure alone, send nothing more").hasSize(1);
    }

    @Test
    void aNewStreakOfTheBusinessFixedCostsSourceSendsAgain() {
        facts.businessFixedCosts = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        notifier.check();
        facts.businessFixedCosts = List.of(failed("2026-12-03T04:30:00Z"), failed("2026-12-02T04:30:00Z"), ok("2026-12-01T04:30:00Z"));
        notifier.check();

        assertThat(ntfy.requests()).as("each streak is its own episode").hasSize(2);
    }

    @Test
    void noSourcesAndNoRecordsSendNothingAndThrowNothing() {
        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        assertThat(sentRows()).isZero();
    }

    // ----- the channel and the switches

    @Test
    void aKindSwitchedOffSendsNothingStoresNothingAndASwitchedOnKindSendsAStreakThatIsStillRunning() {
        facts.afterTax = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        facts.consents = List.of(consent(7, "2026-12-01", 5));
        switchOff(NotificationKind.SOURCE_FAILED);

        notifier.check();

        assertThat(ntfy.requests()).as("only the consent went out").hasSize(1);
        assertThat(sentRows()).isEqualTo(1);

        notifications.save(false, Map.of(NotificationKind.SOURCE_FAILED, true));
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(sentRows()).isEqualTo(2);
    }

    @Test
    void withoutAChannelNothingIsSentNothingIsStoredAndNothingThrows() {
        build("");
        facts.afterTax = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        facts.consents = List.of(consent(7, "2026-12-01", 5));

        notifier.check();

        assertThat(ntfy.requests()).isEmpty();
        assertThat(sentRows()).isZero();
    }

    @Test
    void aSendThatFailedIsTriedAgainAtTheNextCheckAndOnceItWorkedNeverAgain() {
        facts.consents = List.of(consent(7, "2026-12-01", 5));
        ntfy.answer(500);

        notifier.check();
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(sentRows()).isZero();

        ntfy.answer(200);
        notifier.check();
        notifier.check();

        assertThat(ntfy.requests()).hasSize(2);
        assertThat(sentRows()).isEqualTo(1);
    }

    @Test
    void aStepThatFailsDoesNotStopTheOthersAndLogsOnlyTheClassOfTheFailure() {
        facts.consentsFail = true;
        facts.afterTax = List.of(failed("2026-11-26T04:30:00Z"), failed("2026-11-25T04:30:00Z"));
        LogCapture log = LogCapture.open();
        try (log) {
            notifier.check();
        }

        assertThat(ntfy.requests()).as("the after-tax message still went out").hasSize(1);
        List<String> lines = new ArrayList<>(log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(lines).anyMatch(line -> line.contains("IllegalStateException"));
        assertThat(String.join("\n", lines)).doesNotContain("Everyday current account").doesNotContain("NL51XMPL0000000001").doesNotContain("Example Bank");
    }
}
