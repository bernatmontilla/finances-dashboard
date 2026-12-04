package finances.sync;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The data-problem check after *Sync now* (issue #413). The daily run checks once a day; the owner's own sync checks too, so a source that
 * failed for the second day in a row is told at once instead of at the next run. Never at start-up (the owner's decision).
 *
 * <p>{@link #afterSyncNow()} returns at once: the check runs on its own thread, after the same bounded wait as the daily run for the two fetches
 * <em>Sync now</em> started, and it runs even when that wait ran out (a fetch still running is judged later). At most one check is pending: a
 * second <em>Sync now</em> while one is still waiting queues nothing, because the pending check polls {@code idle()} and so covers its fetches too; once the wait is over and the check itself is running, the next *Sync now* queues the next check.
 * Every message still goes through {@link NotificationService#send}, which sends an event once, so a check after *Sync now* and the daily one
 * on the same failure streak send one message. It does not depend on {@code finances.sync.enabled}: that switch is for the daily run only.
 * A failure logs only the class of the exception (hard rule 11) and never reaches the caller.
 */
@Component
public class SyncNowCheck {

    private static final Logger LOG = LoggerFactory.getLogger(SyncNowCheck.class);

    private final AfterTaxService afterTax;
    private final PrivateExpensesService privateExpenses;
    private final DataProblemNotifier notifier;
    private final Duration waitCap;
    private final Duration poll;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "sync-now-check");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier) {
        this(afterTax, privateExpenses, notifier, SyncScheduler.fetchWaitCap(afterTax, privateExpenses), Duration.ofSeconds(1));
    }

    /** With the wait for the fetches given (a test makes it short). */
    SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier, Duration waitCap, Duration poll) {
        this.afterTax = afterTax;
        this.privateExpenses = privateExpenses;
        this.notifier = notifier;
        this.waitCap = waitCap;
        this.poll = poll;
    }

    /** Queues the check and returns at once; does nothing when one is already pending or the application is stopping. */
    public void afterSyncNow() {
        if (!pending.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(this::run);
        } catch (RejectedExecutionException e) {
            pending.set(false);
        }
    }

    private void run() {
        boolean waited = false;
        try {
            waited = SyncScheduler.waitUntil(() -> afterTax.idle() && privateExpenses.idle(), waitCap, poll);
        } finally {
            // Cleared before the check runs, not after: a Sync now that starts a fetch while the check is running queues the next check, which
            // judges that fetch (the single thread keeps the checks one after the other).
            pending.set(false);
        }
        if (!waited) {
            return;
        }
        try {
            notifier.check();
        } catch (RuntimeException e) {
            LOG.warn("The data-problem check after Sync now failed ({}).", e.getClass().getSimpleName());
        }
    }

    /** Whether a check is waiting or running (a test waits for it to end). */
    boolean pending() {
        return pending.get();
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
