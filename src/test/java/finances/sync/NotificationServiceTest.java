package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import finances.LogCapture;
import finances.data.DataFolder;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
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
 * The notification channel (issue #318) on a real migrated SQLite file against a fake ntfy on this machine: what is sent, what is stored, what
 * is kept when something goes wrong, once per event, the owner's switches and the private-host rule. {@link NotificationKind#TEST} is neither
 * switchable nor once per event, so the machinery for later kinds is exercised through the service's two rules. Fictional data only.
 */
class NotificationServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    private static final String TOKEN = "fictional-token-0123456789";
    private static final Predicate<NotificationKind> EVERY_KIND = kind -> true;

    @TempDir
    Path folder;

    DataFolder dataFolder;
    JdbcClient jdbc;
    DataSourceTransactionManager manager;
    FakeNtfy ntfy;
    BankHarness.MovableClock clock;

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
        clock = new BankHarness.MovableClock(NOW);
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    private NtfyClient client(String url, String clickBase, Duration timeout) {
        return new NtfyClient(new NtfyToken(dataFolder), url, clickBase, timeout);
    }

    private NotificationService service() {
        return new NotificationService(jdbc, client(ntfy.url(), "", Duration.ofSeconds(5)), clock, manager);
    }

    /** A service whose every kind can be switched and is sent once per event, as a later kind will be. */
    private NotificationService laterKind() {
        return new NotificationService(jdbc, client(ntfy.url(), "", Duration.ofSeconds(5)), clock, manager, EVERY_KIND, EVERY_KIND);
    }

    private void writeToken(String content) throws IOException {
        Path secrets = folder.resolve("secrets");
        Files.createDirectories(secrets);
        Files.writeString(secrets.resolve("ntfy-token"), content);
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    private static NotificationMessage message() {
        return NotificationMessages.test();
    }

    // ----- no channel

    @Test
    void withoutAChannelNothingIsSentAndNothingIsStored() {
        NotificationService none = new NotificationService(jdbc, client("", "", Duration.ofSeconds(5)), clock, manager);

        assertThat(none.configured()).isFalse();
        assertThat(none.send(NotificationKind.TEST, "any", message())).isEqualTo(NotificationService.Outcome.NOT_CONFIGURED);
        assertThat(none.sendTest()).isEqualTo(NotificationService.TestResult.NOT_CONFIGURED);
        assertThat(ntfy.requests()).isEmpty();
        assertThat(count("notification_sent")).isZero();
        assertThat(count("notification_attempts")).isZero();
    }

    // ----- the test message

    @Test
    void theTestSendsExactlyOneMessageWithTheTitleThePriorityTheTextAndTheLink() {
        NotificationService withLink = new NotificationService(jdbc, client(ntfy.url(), ntfy.base() + "/", Duration.ofSeconds(5)), clock, manager);

        assertThat(withLink.sendTest()).isEqualTo(NotificationService.TestResult.SENT);

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        String title = request.header("Title");
        assertThat(title).startsWith("=?UTF-8?B?").endsWith("?=");
        assertThat(new String(Base64.getDecoder().decode(title.substring(10, title.length() - 2)), java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo("Test from the finances dashboard");
        assertThat(request.header("Priority")).isEqualTo("3");
        assertThat(request.body()).isEqualTo("Notifications reach this device.");
        assertThat(request.header("Click")).isEqualTo(ntfy.base() + "/settings/notifications");
    }

    @Test
    void theTestHasNoLinkWithoutAClickBaseAndNoAuthorizationWithoutAToken() {
        assertThat(service().sendTest()).isEqualTo(NotificationService.TestResult.SENT);

        assertThat(ntfy.requests().getFirst().header("Click")).isNull();
        assertThat(ntfy.requests().getFirst().header("Authorization")).isNull();
    }

    @Test
    void theTestSendsTheBearerTokenWhenTheTokenFileExists() throws Exception {
        writeToken(TOKEN + "\n");

        assertThat(service().sendTest()).isEqualTo(NotificationService.TestResult.SENT);

        assertThat(ntfy.requests().getFirst().header("Authorization")).isEqualTo("Bearer " + TOKEN);
        assertThat(service().tokenPresent()).isTrue();
    }

    @Test
    void aSentTestIsInTheLastSentAndMakesTheNewestSendAndCanBePressedAgain() {
        NotificationService service = service();
        service.sendTest();
        clock.set(NOW.plusSeconds(60));
        assertThat(service.sendTest()).isEqualTo(NotificationService.TestResult.SENT);

        assertThat(ntfy.requests()).as("a test is not once per event").hasSize(2);
        assertThat(service.lastSent(10)).extracting(NotificationService.Sent::kind).containsExactly("test", "test");
        assertThat(service.lastSent(10).getFirst().sentAt()).isEqualTo(NOW.plusSeconds(60));
        NotificationService.Status status = service.status();
        assertThat(status.newestOkAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(status.newest().ok()).isTrue();
        assertThat(service.lastSent(1)).hasSize(1);
    }

    @Test
    void aFreshDatabaseHasNothingSentAndNoAttempt() {
        NotificationService.Status status = service().status();

        assertThat(status.newest()).isNull();
        assertThat(status.newestOkAt()).isNull();
        assertThat(service().lastSent(10)).isEmpty();
    }

    // ----- the failure the overview shows (issue #414)

    private void attempt(String at, String kind, String outcome, String reason, Integer status) {
        jdbc.sql("insert into notification_attempts (at, kind, outcome, reason, status) values (:at, :kind, :outcome, :reason, :status)")
                .param("at", at).param("kind", kind).param("outcome", outcome).param("reason", reason).param("status", status).update();
    }

    @Test
    void failureIsEmptyWithoutAChannelEvenWithAFailedRow() {
        NotificationService none = new NotificationService(jdbc, client("", "", Duration.ofSeconds(5)), clock, manager);
        attempt(NOW.toString(), "test", "failed", "status", 500);

        assertThat(none.failure()).isEmpty();
    }

    @Test
    void failureIsEmptyWithNoAttemptYet() {
        assertThat(service().failure()).isEmpty();
    }

    @Test
    void failureIsEmptyWhenTheNewestAttemptIsOkAfterAnOlderFailure() {
        attempt(NOW.minusSeconds(60).toString(), "test", "failed", "status", 500);
        attempt(NOW.toString(), "test", "ok", null, null);

        assertThat(service().failure()).isEmpty();
    }

    @Test
    void failureIsTheNewestAttemptWhenItFailedAfterAnOlderSuccessWhateverTheKind() {
        attempt(NOW.minusSeconds(60).toString(), "test", "ok", null, null);
        attempt(NOW.toString(), "consent_ending", "failed", "timeout", null);

        assertThat(service().failure()).hasValueSatisfying(failure -> {
            assertThat(failure.ok()).isFalse();
            assertThat(failure.kind()).isEqualTo("consent_ending");
            assertThat(failure.reason()).isEqualTo("timeout");
            assertThat(failure.at()).isEqualTo(NOW);
        });
    }

    @Test
    void aFailedTestSendIsAFailureToo() {
        ntfy.answer(500);
        service().sendTest();

        assertThat(service().failure()).hasValueSatisfying(failure -> {
            assertThat(failure.kind()).isEqualTo("test");
            assertThat(failure.status()).isEqualTo(500);
        });
    }

    // ----- failures

    private void assertFailedAttempt(NotificationService service, String reason, Integer status) {
        assertThat(service.sendTest()).isEqualTo(NotificationService.TestResult.FAILED);
        NotificationService.Attempt attempt = service.status().newest();
        assertThat(attempt.ok()).isFalse();
        assertThat(attempt.kind()).isEqualTo("test");
        assertThat(attempt.reason()).isEqualTo(reason);
        assertThat(attempt.status()).isEqualTo(status);
        assertThat(service.lastSent(10)).as("a failed send stores no sent event").isEmpty();
    }

    @Test
    void anAnswerThatIsNotTwoXxIsAFailedAttemptWithItsStatus() {
        ntfy.answer(500);

        assertFailedAttempt(service(), "status", 500);
    }

    @Test
    void aRedirectThatIsNotFollowedIsAFailedAttempt() {
        ntfy.redirectTo(ntfy.url("/elsewhere"));

        assertFailedAttempt(service(), "status", 302);
        assertThat(ntfy.requests("/elsewhere")).isEmpty();
    }

    @Test
    void aServerThatNeverAnswersIsAFailedAttemptWithATimeout() {
        ntfy.hang();

        assertFailedAttempt(new NotificationService(jdbc, client(ntfy.url(), "", Duration.ofMillis(600)), clock, manager), "timeout", null);
    }

    @Test
    void aHostThatCannotBeReachedIsAFailedAttempt() {
        String gone = ntfy.url();
        ntfy.close();

        assertFailedAttempt(new NotificationService(jdbc, client(gone, "", Duration.ofSeconds(5)), clock, manager), "unreachable", null);
    }

    @Test
    void anUnreadableTokenIsAFailedAttemptAndNothingIsSent() throws Exception {
        writeToken("fictional\u0007token");

        assertFailedAttempt(service(), "token_unreadable", null);
        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void aFailureLogsOnlyTheKindAndTheStatusOrTheCodeNeverTheAddressTheTokenOrTheMessage() throws Exception {
        writeToken(TOKEN);
        NotificationService service = service();
        NotificationService quick = new NotificationService(jdbc, client(ntfy.url(), "", Duration.ofMillis(600)), clock, manager);
        LogCapture appender = LogCapture.open();
        try (appender) {
            service.sendTest();
            ntfy.answer(500);
            service.sendTest();
            ntfy.redirectTo(ntfy.url("/elsewhere"));
            service.sendTest();
            ntfy.hang();
            quick.sendTest();
        }

        List<String> logged = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            if (event.getLoggerName().startsWith("com.sun.net.httpserver")) {
                continue; // the fake server's own logging, not this application's
            }
            logged.add(event.getFormattedMessage());
            for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
                logged.add(proxy.getMessage());
            }
        }
        assertThat(logged).isNotEmpty().anyMatch(line -> line.contains("test") && line.contains("500")).anyMatch(line -> line.contains("timeout"));
        assertThat(String.join("\n", logged)).doesNotContain(TOKEN).doesNotContain("127.0.0.1").doesNotContain(FakeNtfy.PATH)
                .doesNotContain("Test from").doesNotContain("Notifications reach").doesNotContain("Bearer");
    }

    @Test
    void sendNeverThrowsEvenWhenTheDatabaseFailsAfterTheSend() {
        NotificationService service = service();
        jdbc.sql("drop table notification_attempts").update();

        assertThat(service.send(NotificationKind.TEST, "any", message())).isEqualTo(NotificationService.Outcome.FAILED);
        jdbc.sql("drop table notification_switches").update();
        assertThat(laterKind().send(NotificationKind.TEST, "any", message())).isEqualTo(NotificationService.Outcome.FAILED);
    }

    @Test
    void onlyTheNewestTwentyAttemptsAreKept() {
        ntfy.answer(500);
        NotificationService service = service();
        for (int i = 0; i < 25; i++) {
            clock.set(NOW.plusSeconds(i));
            service.sendTest();
        }

        assertThat(count("notification_attempts")).isEqualTo(NotificationService.ATTEMPTS_KEPT);
        assertThat(service.status().newest().at()).isEqualTo(NOW.plusSeconds(24));
        assertThat(jdbc.sql("select min(at) from notification_attempts").query(String.class).single()).isEqualTo(NOW.plusSeconds(5).toString());
    }

    @Test
    void aSendThatIsRunningMakesAnotherTestAnswerBusy() throws Exception {
        ntfy.hang();
        NotificationService slow = new NotificationService(jdbc, client(ntfy.url(), "", Duration.ofMillis(2500)), clock, manager);
        CompletableFuture<NotificationService.TestResult> first = CompletableFuture.supplyAsync(slow::sendTest);
        for (int i = 0; i < 100 && ntfy.requests().isEmpty(); i++) {
            Thread.sleep(50);
        }
        assertThat(ntfy.requests()).hasSize(1);

        assertThat(slow.sendTest()).isEqualTo(NotificationService.TestResult.BUSY);
        assertThat(first.get()).isEqualTo(NotificationService.TestResult.FAILED);
        assertThat(ntfy.requests()).as("the busy press sent nothing").hasSize(1);
    }

    // ----- the IBAN guard (issue #406)

    private static final String GUARD_IBAN = "NL51XMPL0000000001";

    private NotificationMessage messageWith(String title, String text, String pagePath) {
        return new NotificationMessage(NotificationKind.TEST, title, text, 3, pagePath);
    }

    private void assertRefusedAsIban(NotificationService service, NotificationMessage message) {
        long attempts = count("notification_attempts");

        assertThat(service.send(NotificationKind.TEST, "any", message)).isEqualTo(NotificationService.Outcome.FAILED);

        assertThat(ntfy.requests()).isEmpty();
        assertThat(count("notification_sent")).isZero();
        assertThat(count("notification_attempts")).isEqualTo(attempts + 1);
        NotificationService.Attempt newest = service.status().newest();
        assertThat(newest.ok()).isFalse();
        assertThat(newest.reason()).isEqualTo("iban");
        assertThat(newest.status()).isNull();
    }

    @Test
    void aMessageThatLooksLikeAnIbanIsRefusedInTheTitleTheTextOrThePagePath() {
        assertRefusedAsIban(service(), messageWith("Budget " + GUARD_IBAN, "Text", "/budgets"));
        assertRefusedAsIban(service(), messageWith("Title", "Pay " + GUARD_IBAN + " now", "/budgets"));
        assertRefusedAsIban(service(), messageWith("Title", "Text", "/accounts/NL10SHOP0000000101"));
    }

    @Test
    void groupedLowerCaseAndGluedIbansAreRefused() {
        assertRefusedAsIban(service(), messageWith("NL51 XMPL 0000 0000 01", "Text", "/budgets"));
        assertRefusedAsIban(service(), messageWith("nl51xmpl0000000001", "Text", "/budgets"));
        assertRefusedAsIban(service(), messageWith("Title", "AccountNL51XMPL0000000001", "/budgets"));
    }

    @Test
    void theGuardAppliesWithTheIncludeSwitchOnToo() {
        NotificationService service = service();
        service.save(true, Map.of());

        assertRefusedAsIban(service, messageWith("Budget " + GUARD_IBAN, "Text", "/budgets"));
    }

    @Test
    void anIbanThatWasRefusedIsRefusedAgainAndNeverStoredAsSent() {
        NotificationService service = laterKind();
        NotificationMessage held = messageWith("Budget " + GUARD_IBAN, "Text", "/budgets");

        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", held)).isEqualTo(NotificationService.Outcome.FAILED);
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", held)).isEqualTo(NotificationService.Outcome.FAILED);

        assertThat(count("notification_attempts")).isEqualTo(2);
        assertThat(count("notification_sent")).isZero();
        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void theTestMessageIsNeverRefused() {
        assertThat(service().sendTest()).isEqualTo(NotificationService.TestResult.SENT);
        assertThat(ntfy.requests()).hasSize(1);
    }

    @Test
    void aRefusalLogsTheKindAndTheCodeButNeitherTheIbanNorTheTitle() {
        NotificationService service = service();
        LogCapture appender = LogCapture.open();
        try (appender) {
            service.send(NotificationKind.TEST, "any", messageWith("Fictional title " + GUARD_IBAN, "Text", "/budgets"));
        }

        List<String> logged = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            logged.add(event.getFormattedMessage());
        }
        assertThat(logged).anyMatch(line -> line.contains("test") && line.contains("iban"));
        assertThat(String.join("\n", logged)).doesNotContain(GUARD_IBAN).doesNotContain("Fictional title");
    }

    // ----- once per event

    @Test
    void theSameEventIsSentOnceAndAnotherSubjectIsSentAgain() {
        NotificationService service = laterKind();

        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.SENT);
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.ALREADY_SENT);
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-12", message())).isEqualTo(NotificationService.Outcome.SENT);
        assertThat(service.send(NotificationKind.TEST, "budget:2:2026-11", message())).isEqualTo(NotificationService.Outcome.SENT);

        assertThat(ntfy.requests()).hasSize(3);
        assertThat(count("notification_sent")).isEqualTo(3);
    }

    @Test
    void aFailedSendIsTriedAgainAndTheEventIsStoredOnceAfterItWorked() {
        NotificationService service = laterKind();
        ntfy.answer(500);

        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.FAILED);
        assertThat(count("notification_sent")).isZero();
        ntfy.answer(200);
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.SENT);
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.ALREADY_SENT);

        assertThat(count("notification_sent")).isEqualTo(1);
        assertThat(count("notification_attempts")).isEqualTo(2);
        assertThat(ntfy.requests()).hasSize(2);
    }

    @Test
    void anEventThatWasSentIsStillKnownToANewInstanceOnTheSameDatabase() {
        laterKind().send(NotificationKind.TEST, "budget:1:2026-11", message());

        assertThat(laterKind().send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.ALREADY_SENT);
        assertThat(ntfy.requests()).hasSize(1);
    }

    // ----- the owner's switches

    @Test
    void aKindSwitchedOffIsNotSentAndOnAgainIsSent() {
        NotificationService service = laterKind();

        service.save(false, Map.of(NotificationKind.TEST, false));

        assertThat(service.enabled(NotificationKind.TEST)).isFalse();
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.SWITCHED_OFF);
        assertThat(ntfy.requests()).isEmpty();
        assertThat(count("notification_attempts")).isZero();
        service.save(false, Map.of(NotificationKind.TEST, true));
        assertThat(service.send(NotificationKind.TEST, "budget:1:2026-11", message())).isEqualTo(NotificationService.Outcome.SENT);
    }

    @Test
    void aKindWithNoStoredSwitchIsOnAndTheTestCannotBeSwitched() {
        assertThat(laterKind().enabled(NotificationKind.TEST)).isTrue();
        assertThat(service().enabled(NotificationKind.TEST)).isTrue();
        assertThat(NotificationKind.TEST.switchable()).isFalse();
        assertThat(NotificationKind.TEST.oncePerEvent()).isFalse();
        assertThat(NotificationKind.switchableKinds()).containsExactly(NotificationKind.CONSENT_ENDING, NotificationKind.SOURCE_FAILED, NotificationKind.BACKUP_FAILED,
                NotificationKind.BUDGET_PASSED, NotificationKind.BUDGET_NEAR, NotificationKind.SPENDING_HIGH, NotificationKind.FREE_TO_SPEND_LOW,
                NotificationKind.BUSINESS_AVAILABLE_LOW, NotificationKind.FORECAST_LOW,
                NotificationKind.FIXED_COST_PRICE_CHANGED, NotificationKind.FIXED_COST_MISSING, NotificationKind.FIXED_COST_FOUND, NotificationKind.GOAL_UNDER_WATER,
                NotificationKind.GOAL_PAST_DATE, NotificationKind.WEEKLY_SPENDING, NotificationKind.WEEKLY_DIGEST);
    }

    @Test
    void aKindThatCannotBeSwitchedIsRefusedAndNothingIsStored() {
        NotificationService service = service();

        assertThatThrownBy(() -> service.save(true, Map.of(NotificationKind.TEST, false))).isInstanceOf(IllegalArgumentException.class);

        assertThat(service.includeAmountsAndNames()).isFalse();
        assertThat(service.storedSettings().changedAt()).isNull();
        assertThat(service.storedSwitches()).isEmpty();
    }

    @Test
    void theIncludeSwitchIsOffUntilTheOwnerTurnsItOnAndKeepsItsMoment() {
        NotificationService service = service();
        assertThat(service.includeAmountsAndNames()).isFalse();
        assertThat(service.storedSettings()).isEqualTo(new NotificationService.StoredSettings(false, 0, null));

        service.save(true, Map.of());

        assertThat(service.includeAmountsAndNames()).isTrue();
        assertThat(service.storedSettings()).isEqualTo(new NotificationService.StoredSettings(true, 0, NOW));
        assertThat(service().includeAmountsAndNames()).as("a new instance on the same database").isTrue();
        service.save(false, Map.of());
        assertThat(service.includeAmountsAndNames()).isFalse();
    }

    // ----- the free-to-spend threshold and the episodes (issue #320)

    @Test
    void theThresholdIsZeroUntilSavedIsStoredInCentsAndKeptByASaveWithoutIt() {
        NotificationService service = service();
        assertThat(service.freeToSpendBelow().cents()).isZero();

        service.save(true, 2500L, Map.of());

        assertThat(service.freeToSpendBelow().cents()).isEqualTo(2500);
        assertThat(service.storedSettings()).isEqualTo(new NotificationService.StoredSettings(true, 2500, NOW));
        service.save(false, Map.of());
        assertThat(service.freeToSpendBelow().cents()).as("a save that does not name it keeps it").isEqualTo(2500);
        service.save(false, 0L, Map.of());
        assertThat(service.freeToSpendBelow().cents()).isZero();
    }

    @Test
    void theBusinessThresholdIsZeroUntilSavedHasItsOwnValueAndIsKeptByASaveWithoutIt() {
        NotificationService service = service();
        assertThat(service.businessAvailableBelow().cents()).isZero();

        service.save(true, 2500L, 7500L, null, null, Map.of());

        assertThat(service.businessAvailableBelow().cents()).isEqualTo(7500);
        assertThat(service.freeToSpendBelow().cents()).as("the private threshold is its own").isEqualTo(2500);
        service.save(false, 3000L, Map.of());
        assertThat(service.businessAvailableBelow().cents()).as("a save that does not name it keeps it").isEqualTo(7500);
        service.save(false, null, 0L, null, null, Map.of());
        assertThat(service.businessAvailableBelow().cents()).isZero();
        assertThat(service.freeToSpendBelow().cents()).isEqualTo(3000);
    }

    @Test
    void theForecastThresholdIsNotSetUntilSavedCanBeClearedAndIsRefusedOutsideItsRange() {
        NotificationService service = service();
        assertThat(service.forecastWarnBelow()).as("none set: the configuration applies").isEmpty();

        service.saveForecastWarnBelow(25_000L);
        assertThat(service.forecastWarnBelow()).hasValueSatisfying(m -> assertThat(m.cents()).isEqualTo(25_000));
        service.saveForecastWarnBelow(0L);
        assertThat(service.forecastWarnBelow()).as("zero is a value, not 'none'").hasValueSatisfying(m -> assertThat(m.cents()).isZero());

        assertThatThrownBy(() -> service.saveForecastWarnBelow(-1L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveForecastWarnBelow(100_000_001L)).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.forecastWarnBelow()).hasValueSatisfying(m -> assertThat(m.cents()).isZero());

        service.save(true, 100L, 200L, null, null, Map.of());
        assertThat(service.forecastWarnBelow()).as("the other settings never touch it").isPresent();
        service.saveForecastWarnBelow(null);
        assertThat(service.forecastWarnBelow()).isEmpty();
    }

    @Test
    void aBusinessThresholdBelowZeroOrAboveOneMillionEuroIsRefusedAndNothingIsStored() {
        NotificationService service = service();
        service.save(true, null, 2500L, null, null, Map.of());

        assertThatThrownBy(() -> service.save(false, 100L, -1L, null, null, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.save(false, 100L, 100_000_001L, null, null, Map.of())).isInstanceOf(IllegalArgumentException.class);

        assertThat(service.businessAvailableBelow().cents()).isEqualTo(2500);
        assertThat(service.freeToSpendBelow().cents()).isZero();
        service.save(false, null, 100_000_000L, null, null, Map.of());
        assertThat(service.businessAvailableBelow().cents()).isEqualTo(100_000_000L);
    }

    @Test
    void aThresholdBelowZeroOrAboveOneMillionEuroIsRefusedAndNothingIsStored() {
        NotificationService service = service();
        service.save(true, 2500L, Map.of());

        assertThatThrownBy(() -> service.save(false, -1L, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.save(false, 100_000_001L, Map.of())).isInstanceOf(IllegalArgumentException.class);

        assertThat(service.freeToSpendBelow().cents()).isEqualTo(2500);
        assertThat(service.includeAmountsAndNames()).isTrue();
        service.save(true, 100_000_000L, Map.of());
        assertThat(service.freeToSpendBelow().cents()).isEqualTo(100_000_000L);
    }

    @Test
    void anEpisodeKeepsItsStartWhileOpenAndANewOneStartsAfterItEnds() {
        NotificationService service = service();

        Instant first = service.openEpisode(NotificationKind.FREE_TO_SPEND_LOW);
        clock.set(NOW.plusSeconds(86400));
        Instant again = service.openEpisode(NotificationKind.FREE_TO_SPEND_LOW);
        Instant other = service.openEpisode(NotificationKind.FORECAST_LOW);
        service.closeEpisode(NotificationKind.FREE_TO_SPEND_LOW);
        Instant next = service.openEpisode(NotificationKind.FREE_TO_SPEND_LOW);

        assertThat(first).isEqualTo(NOW);
        assertThat(again).isEqualTo(NOW);
        assertThat(other).as("each kind has its own episode").isEqualTo(NOW.plusSeconds(86400));
        assertThat(next).isEqualTo(NOW.plusSeconds(86400));
        service.closeEpisode(NotificationKind.FORECAST_LOW);
        service.closeEpisode(NotificationKind.FORECAST_LOW);
    }

    @Test
    void aSwitchKeepsItsMomentUntilItsStateChanges() {
        NotificationService service = laterKind();
        service.save(false, Map.of(NotificationKind.TEST, true));
        assertThat(service.storedSwitches()).as("the default state stores no row").isEmpty();

        service.save(false, Map.of(NotificationKind.TEST, false));
        clock.set(NOW.plusSeconds(60));
        service.save(true, Map.of(NotificationKind.TEST, false));

        assertThat(service.storedSwitches()).containsExactly(new NotificationService.StoredSwitch("test", false, NOW));
        clock.set(NOW.plusSeconds(120));
        service.save(true, Map.of(NotificationKind.TEST, true));
        assertThat(service.storedSwitches()).containsExactly(new NotificationService.StoredSwitch("test", true, NOW.plusSeconds(120)));
    }

    // ----- warnings

    @Test
    void theHostWarningShowsOnlyWhenTheSwitchIsOnAndTheHostIsNotPrivate() {
        for (String host : new String[] {"localhost", "100.101.102.103", "ntfy.local", "ntfy.example.com"}) {
            NotificationService service = new NotificationService(jdbc, client("https://" + host + "/topic", "", Duration.ofSeconds(5)), clock, manager);
            service.save(false, Map.of());
            assertThat(service.hostWarning()).as(host + " with the switch off").isFalse();
            service.save(true, Map.of());
            assertThat(service.hostWarning()).as(host + " with the switch on").isEqualTo(host.equals("ntfy.example.com"));
        }
    }

    @Test
    void withoutAChannelThereIsNoHostWarning() {
        NotificationService none = new NotificationService(jdbc, client("", "", Duration.ofSeconds(5)), clock, manager);
        none.save(true, Map.of());

        assertThat(none.hostWarning()).isFalse();
    }

    @Test
    void aTokenOverPlainHttpToAnotherHostIsWarnedAboutButNotToThisMachineOrOverHttps() throws Exception {
        writeToken(TOKEN);
        NotificationService other = new NotificationService(jdbc, client("http://ntfy.example.com/topic", "", Duration.ofSeconds(5)), clock, manager);
        NotificationService here = service();
        NotificationService secure = new NotificationService(jdbc, client("https://ntfy.example.com/topic", "", Duration.ofSeconds(5)), clock, manager);

        assertThat(other.tokenOverPlainHttp()).isTrue();
        assertThat(here.tokenOverPlainHttp()).isFalse();
        assertThat(secure.tokenOverPlainHttp()).isFalse();
        Files.delete(folder.resolve("secrets").resolve("ntfy-token"));
        assertThat(other.tokenOverPlainHttp()).isFalse();
    }

    @Test
    void privateHostsAreThisMachineAPrivateNetworkAddressAndANameThatIsNotOnTheInternet() {
        for (String host : new String[] {"localhost", "LOCALHOST.", "127.0.0.1", "10.0.0.5", "172.16.0.1", "172.31.255.1", "192.168.1.5",
                "100.64.0.1", "100.101.102.103", "100.127.255.255", "[::1]", "::1", "fd12:3456::1", "fc00::1", "ntfy", "ntfy.local", "box.lan",
                "box.internal", "box.home.arpa", "box.tail1234.ts.net"}) {
            assertThat(NotificationService.privateHost(host)).as(host).isTrue();
        }
        for (String host : new String[] {"ntfy.example.com", "example.com", "8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.0.1", "100.63.255.255",
                "100.128.0.1", "999.1.1.1", "fe80::1", "2001:db8::1", "local.example.com", "[2001:db8::1]", "", "  "}) {
            assertThat(NotificationService.privateHost(host)).as(host).isFalse();
        }
        assertThat(NotificationService.privateHost(null)).isFalse();
    }
}
