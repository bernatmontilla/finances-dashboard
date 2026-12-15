package finances.sync;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The checks after *Sync now*: the data-problem check (issue #413), the money-warning check (issue #485) and the fixed-cost and goal check
 * (issue #460). The daily run checks once a day; the owner's own sync checks too, so a source that failed for the second day in a row, a budget
 * that passed its limit, a fixed cost that changed price or a goal that went under water is told at once instead of at the next run. Never at
 * start-up (the owner's decision). The data-problem check runs first, then the money-warning check, then the fixed-cost and goal check, the
 * order of the daily run; each one is tried on its own, so one that fails does not stop the others.
 *
 * <p>After a bank link's first sync (issue #486, {@link #afterLinkSync()}) only the data-problem check runs, the same way; never after a
 * source's *Test* button, which shows its own result.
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
    private final BusinessFixedCostsService businessFixedCosts;
    private final DataProblemNotifier notifier;
    private final MoneyWarningNotifier moneyWarningNotifier;
    private final FixedCostGoalNotifier fixedCostGoalNotifier;
    private final Duration waitCap;
    private final Duration poll;
    private BusinessAvailableHistory history;
    private PrivateFreeToSpendHistory privateHistory;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final AtomicBoolean pendingLink = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "sync-now-check");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts,
            DataProblemNotifier notifier, MoneyWarningNotifier moneyWarningNotifier, FixedCostGoalNotifier fixedCostGoalNotifier) {
        this(afterTax, privateExpenses, businessFixedCosts, notifier, moneyWarningNotifier, fixedCostGoalNotifier,
                SyncScheduler.fetchWaitCap(afterTax, privateExpenses, businessFixedCosts), Duration.ofSeconds(1));
    }

    /** With the wait for the fetches given (a test makes it short) and no fixed-cost and goal check. */
    SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier, Duration waitCap, Duration poll) {
        this(afterTax, privateExpenses, notifier, null, waitCap, poll);
    }

    /** With the wait for the fetches given; a {@code null} fixed-cost and goal notifier is skipped. */
    SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier,
            FixedCostGoalNotifier fixedCostGoalNotifier, Duration waitCap, Duration poll) {
        this(afterTax, privateExpenses, notifier, null, fixedCostGoalNotifier, waitCap, poll);
    }

    /** With everything given; a {@code null} money-warning or fixed-cost and goal notifier is skipped. */
    SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier,
            MoneyWarningNotifier moneyWarningNotifier, FixedCostGoalNotifier fixedCostGoalNotifier, Duration waitCap, Duration poll) {
        this(afterTax, privateExpenses, null, notifier, moneyWarningNotifier, fixedCostGoalNotifier, waitCap, poll);
    }

    /** With the business-fixed-costs source too (issue #491); {@code null} means there is none to wait for. */
    SyncNowCheck(AfterTaxService afterTax, PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts,
            DataProblemNotifier notifier, MoneyWarningNotifier moneyWarningNotifier, FixedCostGoalNotifier fixedCostGoalNotifier, Duration waitCap,
            Duration poll) {
        this.afterTax = afterTax;
        this.privateExpenses = privateExpenses;
        this.businessFixedCosts = businessFixedCosts;
        this.notifier = notifier;
        this.moneyWarningNotifier = moneyWarningNotifier;
        this.fixedCostGoalNotifier = fixedCostGoalNotifier;
        this.waitCap = waitCap;
        this.poll = poll;
    }

    /** Set by Spring (issue #276); a test that builds the check by hand records nothing. */
    @Autowired(required = false)
    void setHistory(BusinessAvailableHistory history) {
        this.history = history;
    }

    /** Set by Spring (issue #601); a test that builds the check by hand records nothing. */
    @Autowired(required = false)
    void setPrivateHistory(PrivateFreeToSpendHistory privateHistory) {
        this.privateHistory = privateHistory;
    }

    /** Queues the check and returns at once; does nothing when one is already pending or the application is stopping. */
    public void afterSyncNow() {
        queue(pending, true);
    }

    /**
     * After a bank link's first sync (issue #486): queues the data-problem check alone, on the same thread and after the same wait. A pending
     * <em>Sync now</em> check covers it (it runs that check too), so nothing is queued then.
     */
    public void afterLinkSync() {
        if (pending.get()) {
            return;
        }
        queue(pendingLink, false);
    }

    private void queue(AtomicBoolean flag, boolean everything) {
        if (!flag.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> run(flag, everything));
        } catch (RejectedExecutionException e) {
            flag.set(false);
        }
    }

    /** Records today's figure after Sync now; a failure is logged by its class only and never stops the checks. */
    private static void record(DailyHistory recorder, String figure) {
        if (recorder == null) {
            return;
        }
        try {
            recorder.record();
        } catch (RuntimeException e) {
            LOG.warn("Recording {} after Sync now failed ({}).", figure, e.getClass().getSimpleName());
        }
    }

    private void run(AtomicBoolean flag, boolean everything) {
        boolean waited = false;
        try {
            waited = SyncScheduler.waitUntil(
                    () -> afterTax.idle() && privateExpenses.idle() && (businessFixedCosts == null || businessFixedCosts.idle()), waitCap, poll);
        } finally {
            // Cleared before the check runs, not after: a Sync now that starts a fetch while the check is running queues the next check, which
            // judges that fetch (the single thread keeps the checks one after the other).
            flag.set(false);
        }
        if (!waited) {
            return;
        }
        if (everything) {
            record(history, "Business available");
            record(privateHistory, "Private free to spend");
        }
        String after = everything ? "Sync now" : "a bank link's first sync";
        try {
            notifier.check();
        } catch (RuntimeException e) {
            LOG.warn("The data-problem check after {} failed ({}).", after, e.getClass().getSimpleName());
        }
        if (!everything) {
            return;
        }
        if (moneyWarningNotifier != null) {
            try {
                moneyWarningNotifier.check();
            } catch (RuntimeException e) {
                LOG.warn("The money-warning check after Sync now failed ({}).", e.getClass().getSimpleName());
            }
        }
        if (fixedCostGoalNotifier != null) {
            try {
                fixedCostGoalNotifier.check();
            } catch (RuntimeException e) {
                LOG.warn("The fixed-cost and goal check after Sync now failed ({}).", e.getClass().getSimpleName());
            }
        }
    }

    /** Whether a check is waiting or running (a test waits for it to end). */
    boolean pending() {
        return pending.get() || pendingLink.get();
    }

    @PreDestroy
    void stop() {
        ExecutorStop.shutdownAndAwait(executor, "sync-now-check");
    }

    /** For tests: stops the thread and waits for it to end, so that nothing writes to the data folder once it is removed (#327). */
    boolean stopAndAwait(Duration timeout) throws InterruptedException {
        executor.shutdownNow();
        return executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }
}
