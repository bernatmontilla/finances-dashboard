package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.data.DataFolder;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The thread of the weekly digest (issue #322): nothing starts when the sync is off, start-up checks once, every run queues the next one. Fictional data only. */
class WeeklyDigestSchedulerTest {

    @TempDir
    Path folder;

    DataFolder dataFolder;
    NotificationService notifications;
    BankHarness.MovableClock clock = new BankHarness.MovableClock(Instant.parse("2026-11-29T18:00:00Z"));
    AtomicInteger checks = new AtomicInteger();
    boolean checkThrows;
    WeeklyDigestScheduler scheduler;

    @BeforeEach
    void open() throws Exception {
        dataFolder = DataFolder.open(folder.toString());
        SQLiteConfig config = new SQLiteConfig();
        config.setBusyTimeout(5000);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dataFolder.databaseFile());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        notifications = new NotificationService(JdbcClient.create(dataSource), new NtfyClient(new NtfyToken(dataFolder), "", "", Duration.ofSeconds(5)), clock,
                new DataSourceTransactionManager(dataSource));
        WeeklyDigestNotifier notifier = new WeeklyDigestNotifier(notifications, () -> new WeeklyDigestNotifier.Counts(1, 0, 0), clock) {
            @Override
            public void check() {
                checks.incrementAndGet();
                if (checkThrows) {
                    throw new IllegalStateException("Going out Corner Grocery 1,234.56");
                }
            }
        };
        scheduler = new WeeklyDigestScheduler(notifier, notifications, clock, true);
    }

    @AfterEach
    void close() throws Exception {
        scheduler.stop();
        dataFolder.close();
    }

    private void waitFor(java.util.function.BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    @Test
    void withTheSyncSwitchedOffNothingIsStartedAndRescheduleDoesNothing() throws Exception {
        WeeklyDigestScheduler off = new WeeklyDigestScheduler(new WeeklyDigestNotifier(notifications, () -> new WeeklyDigestNotifier.Counts(1, 0, 0), clock) {
            @Override
            public void check() {
                checks.incrementAndGet();
            }
        }, notifications, clock, false);

        off.start();
        off.reschedule();
        Thread.sleep(200);

        assertThat(checks.get()).isZero();
        assertThat(off.queuedRuns()).isZero();
    }

    @Test
    void startUpChecksOnceAndQueuesTheNextRun() throws Exception {
        scheduler.start();
        waitFor(() -> checks.get() == 1 && scheduler.queuedRuns() == 1);

        scheduler.start();
        Thread.sleep(100);

        assertThat(checks.get()).as("a second start does nothing").isEqualTo(1);
        assertThat(scheduler.queuedRuns()).isEqualTo(1);
    }

    @Test
    void aCheckThatThrowsStillQueuesTheNextRun() throws Exception {
        checkThrows = true;

        scheduler.start();
        waitFor(() -> checks.get() == 1 && scheduler.queuedRuns() == 1);
    }

    @Test
    void aRunQueuesTheNextOneAndRescheduleReplacesTheQueuedRun() throws Exception {
        scheduler.start();
        waitFor(() -> scheduler.queuedRuns() == 1);

        notifications.save(false, null, 1, "07:30", Map.of());
        scheduler.reschedule();

        assertThat(scheduler.queuedRuns()).isEqualTo(2);
        assertThat(checks.get()).as("rescheduling checks nothing").isEqualTo(1);
    }

    @Test
    void theNextRunIsWorkedOutFromTheStoredDayAndTime() {
        assertThat(WeeklyDigestScheduler.untilNext(clock, new NotificationService.DigestSchedule(7, LocalTime.of(19, 0)))).isEqualTo(Duration.ofHours(1));
        clock.set(Instant.parse("2026-11-29T19:00:00Z"));
        assertThat(WeeklyDigestScheduler.untilNext(clock, new NotificationService.DigestSchedule(7, LocalTime.of(19, 0)))).isEqualTo(Duration.ofDays(7));
    }
}
