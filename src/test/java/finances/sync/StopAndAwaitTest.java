package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Freshness;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A test that starts a fetch, a check or the daily run must end its thread before JUnit removes the data folder (#327): the harness
 * stops what a test registered with {@code own} and waits for it. Fictional data only.
 */
class StopAndAwaitTest {

    @TempDir
    Path folder;

    BankHarness h;
    FakeAfterTaxSource source;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeAfterTaxSource();
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private AfterTaxService afterTax() {
        return new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(), Duration.ofSeconds(30)),
                new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
    }

    @Test
    void aFetchThatIsStillRunningIsEndedAndTheServiceIsIdle() throws Exception {
        AfterTaxService service = afterTax();
        source.hang();
        service.start(AfterTaxService.Trigger.USER);
        assertThat(service.idle()).as("the fetch is waiting for the hanging source").isFalse();

        assertThat(service.stopAndAwait(Duration.ofSeconds(10))).isTrue();

        assertThat(service.idle()).isTrue();
    }

    @Test
    void aCheckThatIsStillWaitingIsEnded() throws Exception {
        AfterTaxService service = afterTax();
        source.hang();
        service.start(AfterTaxService.Trigger.USER);
        SyncNowCheck check = new SyncNowCheck(service, h.privateExpenses, new DataProblemNotifier(null, null, java.time.Clock.systemUTC()) {
            @Override
            public void check() {
            }
        }, Duration.ofSeconds(60), Duration.ofMillis(20));
        check.afterSyncNow();
        assertThat(check.pending()).isTrue();

        assertThat(check.stopAndAwait(Duration.ofSeconds(10))).isTrue();
        assertThat(service.stopAndAwait(Duration.ofSeconds(10))).isTrue();
    }

    @Test
    void aSchedulerThatWasNeverStartedHasNothingToWaitFor() throws Exception {
        SyncScheduler scheduler = new SyncScheduler(h.sync, afterTax(), h.privateExpenses, null, h.clock, false, "04:30", Duration.ofSeconds(1),
                Duration.ofMillis(20));

        assertThat(scheduler.stopAndAwait(Duration.ofSeconds(1))).isTrue();
    }

    @Test
    void aSchedulerThatWasStartedIsEndedAndWaitedFor() throws Exception {
        SyncScheduler scheduler = new SyncScheduler(h.sync, afterTax(), h.privateExpenses, null, h.clock, true, "04:30", Duration.ofSeconds(1),
                Duration.ofMillis(20));
        scheduler.start();

        assertThat(scheduler.stopAndAwait(Duration.ofSeconds(10))).isTrue();
    }

    @Test
    void theHarnessEndsTheThreadsOfWhatItOwnsBeforeItRemovesTheFolder() throws Exception {
        AfterTaxService service = h.own(afterTax());
        source.hang();
        service.start(AfterTaxService.Trigger.USER);
        TimeUnit.MILLISECONDS.sleep(50);
        source.close();

        h.close();

        assertThat(service.idle()).isTrue();
        assertThat(folder.resolve("data")).doesNotExist();
    }
}
