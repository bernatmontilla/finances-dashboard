package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.Freshness;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code @PreDestroy} of every service that owns a thread waits for that thread (issue #796): a check or fetch that is still reading SQLite when the
 * application context closes holds a connection after the close, and a test removes its data folder right after. Fictional data only.
 */
class ExecutorStopTest {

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

    /** A thread that ignores its interrupt until it is told to go, as a thread in the middle of a JDBC call does. */
    private static ExecutorService busyThread(String name, CountDownLatch started, CountDownLatch release, AtomicBoolean ended) {
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
        executor.execute(() -> {
            started.countDown();
            boolean done = false;
            while (!done) {
                try {
                    done = release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    // keeps working, as a query that was started does
                }
            }
            ended.set(true);
        });
        return executor;
    }

    @Test
    void shuttingDownWaitsForAThreadThatIsStillWorking() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean ended = new AtomicBoolean();
        ExecutorService executor = busyThread("test-busy", started, release, ended);
        assertThat(started.await(10, TimeUnit.SECONDS)).as("the thread started").isTrue();
        Thread.ofPlatform().start(() -> {
            try {
                TimeUnit.MILLISECONDS.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            release.countDown();
        });

        ExecutorStop.shutdownAndAwait(executor, "test-busy", Duration.ofSeconds(10));

        assertThat(ended).as("the work was over when the shutdown returned").isTrue();
        assertThat(executor.isTerminated()).isTrue();
    }

    @Test
    void aThreadThatDoesNotEndInTimeFailsTheShutdownAndTheMessageNamesTheThread() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = busyThread("test-stuck", started, release, new AtomicBoolean());
        assertThat(started.await(10, TimeUnit.SECONDS)).as("the thread started").isTrue();
        try {
            assertThatThrownBy(() -> ExecutorStop.shutdownAndAwait(executor, "test-stuck", Duration.ofMillis(100)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("test-stuck");
        } finally {
            release.countDown();
        }
    }

    @Test
    void aCheckThatIsRunningWhenTheApplicationStopsIsFinishedBeforeStopReturns() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        SyncNowCheck check = new SyncNowCheck(afterTax(), h.privateExpenses, new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                started.countDown();
                try {
                    TimeUnit.MILLISECONDS.sleep(300); // a query that is already running does not stop for an interrupt
                } catch (InterruptedException e) {
                    try {
                        TimeUnit.MILLISECONDS.sleep(300);
                    } catch (InterruptedException again) {
                        Thread.currentThread().interrupt();
                    }
                }
                finished.set(true);
            }
        }, Duration.ofSeconds(5), Duration.ofMillis(20));
        check.afterLinkSync();
        assertThat(started.await(10, TimeUnit.SECONDS)).as("the thread started").isTrue();

        check.stop();

        assertThat(finished).as("the check had ended when stop returned").isTrue();
    }

    @Test
    void everyClassThatOwnsAnExecutorWaitsForItInItsPreDestroy() throws Exception {
        try (java.util.stream.Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                if (!source.contains("Executors.new") || !source.contains("@PreDestroy")) {
                    continue;
                }
                int stop = source.indexOf("@PreDestroy");
                String body = source.substring(stop, source.indexOf("\n    }\n", stop));
                assertThat(body).as(file + " waits for its thread through ExecutorStop in its @PreDestroy, not only shutdownNow()").contains("ExecutorStop.");
            }
        }
    }

    @Test
    void theGuardFindsTheSixServicesThatOwnAThread() throws Exception {
        try (java.util.stream.Stream<Path> files = Files.walk(Path.of("src/main/java/finances/sync"))) {
            long found = files.filter(f -> f.toString().endsWith(".java")).filter(f -> {
                try {
                    String source = Files.readString(f);
                    return source.contains("Executors.new") && source.contains("@PreDestroy");
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).count();
            assertThat(found).isEqualTo(6);
        }
    }
}
