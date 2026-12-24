package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.data.DataFolder;
import finances.money.SpendingSignals;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;

/** The weekly message about everyday spending (docs/decisions/spending-messages.md) against a fake channel. Fictional data only. */
class WeeklySpendingNotifierTest {

    @TempDir
    Path folder;

    private DataFolder dataFolder;
    private JdbcClient jdbc;
    private DataSourceTransactionManager manager;
    private FakeNtfy ntfy;
    private final BankHarness.MovableClock clock = new BankHarness.MovableClock(Instant.parse("2026-11-29T19:00:00Z")); // a Sunday, the due moment
    private NotificationService notifications;
    private WeeklySpendingNotifier notifier;
    private final List<LocalDate> asked = new ArrayList<>();
    private OptionalLong usual = OptionalLong.of(10_000);
    private long spent = 15_000;
    private boolean stale;
    private boolean fails;

    @BeforeEach
    void open() throws Exception {
        dataFolder = DataFolder.open(folder.toString());
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + dataFolder.databaseFile());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        ntfy = new FakeNtfy();
        build(ntfy.url());
    }

    private void build(String url) {
        notifications = new NotificationService(jdbc, new NtfyClient(new NtfyToken(dataFolder), url, ntfy.base() + "/", Duration.ofSeconds(5)), clock, manager);
        notifier = new WeeklySpendingNotifier(notifications, this::week, clock);
    }

    private WeeklySpendingNotifier.Facts week(LocalDate to) {
        asked.add(to);
        if (fails) {
            throw new IllegalStateException("Going out Corner Grocery 1,234.56 NL51XMPL0000000001");
        }
        SpendingSignals.Week week = new SpendingSignals.Week(to.minusDays(6), to, usual.isEmpty() ? 0 : 12, spent, usual,
                Optional.of(new SpendingSignals.Above(3, 4_000, Optional.of("Corner Grocery"))), !stale);
        return new WeeklySpendingNotifier.Facts(week, "Going out");
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    @Test
    void atTheDueMomentTheSevenDaysUpToTheDayBeforeAreToldOnceAWeekWithoutAnAmountOrAShop() {
        assertThat(notifier.check()).isFalse();
        clock.set(Instant.parse("2026-12-01T08:00:00Z"));
        assertThat(notifier.check()).isFalse();

        assertThat(asked).as("later in the week it is still about the same days").containsOnly(LocalDate.parse("2026-11-28"));
        assertThat(ntfy.requests()).hasSize(1);
        assertThat(ntfy.requests().getFirst().body())
                .isEqualTo("You spent more than usual in the seven days up to 2026-11-28. Furthest above usual: Going out.");
        assertThat(jdbc.sql("select kind || ' ' || subject from notification_sent").query(String.class).single()).isEqualTo("weekly_spending weekly_spending:2026-W48");

        clock.set(Instant.parse("2026-12-06T19:00:00Z"));
        notifier.check();
        assertThat(ntfy.requests()).hasSize(2);
    }

    @Test
    void theAmountsAndTheShopAreAddedOnlyWhenTheOwnerAllowsItAndNothingIsStale() {
        notifications.save(true, Map.of());
        notifier.check();
        assertThat(ntfy.requests().getFirst().body()).contains("€150.00, usually €100.00.").contains("Going out, by €40.00. Most of it went to Corner Grocery.");

        stale = true;
        clock.set(Instant.parse("2026-12-06T19:00:00Z"));
        notifier.check();
        assertThat(ntfy.requests().getLast().body()).doesNotContain("€").doesNotContain("Corner Grocery").contains("out of date");
    }

    @Test
    void withoutAUsualWeekOrWithoutAnySpendingNothingIsSent() {
        usual = OptionalLong.empty();
        assertThat(notifier.check()).isFalse();
        usual = OptionalLong.of(0);
        spent = 0;
        assertThat(notifier.check()).isFalse();

        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void switchedOffOrWithoutAChannelNothingIsWorkedOut() {
        notifications.save(false, Map.of(NotificationKind.WEEKLY_SPENDING, false));
        assertThat(notifier.check()).isFalse();
        notifications.save(false, Map.of(NotificationKind.WEEKLY_SPENDING, true));
        build("");
        assertThat(notifier.check()).isFalse();

        assertThat(asked).isEmpty();
        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void aFailedSendAndAFailedCheckAskForAnotherTryAndLogNoDetail() {
        ntfy.answer(500);
        assertThat(notifier.check()).isTrue();
        fails = true;
        LogCapture log = LogCapture.open();
        try (log) {
            assertThat(notifier.check()).isTrue();
        }
        assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage).contains("The weekly spending check failed (IllegalStateException).")
                .noneMatch(line -> line.contains("Corner Grocery") || line.contains("1,234.56"));
    }
}
