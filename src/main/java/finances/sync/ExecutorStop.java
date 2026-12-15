package finances.sync;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Ends the thread of a service when the application closes, and waits for it (issue #796). {@code shutdownNow()} only interrupts: a fetch or check that is
 * in the middle of a database call keeps its SQLite connection until the call returns, so a context that did not wait was "closed" while a connection was
 * still open, and SQLite removed {@code finances.db-shm} some milliseconds later. The wait has a cap; a thread that is still running after it fails the
 * shutdown with its name, which holds no data.
 */
final class ExecutorStop {

    /** How long a closing application waits for one thread; a fetch has a 10 s cap of its own and reacts to an interrupt. */
    static final Duration WAIT = Duration.ofSeconds(10);

    private ExecutorStop() {
    }

    static void shutdownAndAwait(ExecutorService executor, String threadName) {
        shutdownAndAwait(executor, threadName, WAIT);
    }

    static void shutdownAndAwait(ExecutorService executor, String threadName, Duration wait) {
        executor.shutdownNow();
        awaitEnd(executor, threadName, wait);
    }

    /** For a service whose lock must not be held while it waits: the thread needs that lock to end. */
    static void awaitEnd(ExecutorService executor, String threadName, Duration wait) {
        try {
            if (!executor.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("The thread " + threadName + " did not end within " + wait.toSeconds() + " s of the shutdown.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
