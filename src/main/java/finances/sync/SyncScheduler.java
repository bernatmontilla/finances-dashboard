package finances.sync;

import finances.accounts.FixedCostCatchUp;
import finances.settings.AutomationSettings;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * The daily sync, once a day at the time the owner set in Settings, else at {@code finances.sync.time} (HH:mm in the owner's time zone, default 04:30).
 * It is a background run: no PSU headers. It does nothing when no Enable Banking application is configured.
 * With {@code finances.sync.enabled=false} there is no sync, no fetch and no check, but the run still matches the fixed costs and proposes
 * new ones (issue #508): a new day opens the match window of a charge that is already booked whatever the switch says.
 * A run missed because the application was not running is not made up: the next run fetches from the last
 * success, so nothing is lost.
 *
 * <p>When the bank sync did not store anything itself (nothing configured, busy, failed, or no account synced) the run still matches the
 * fixed costs and proposes new ones (issue #378), because a new day can open the match window of a charge that is already booked; this
 * comes before the checks, so the fixed-cost check sees the new links. A sync that synced an account already did both.
 *
 * <p>After the bank sync the run waits (bounded) for the fetches it started, then {@link DataProblemNotifier#check()} looks for data
 * problems to tell the owner about (issue #319), {@link MoneyWarningNotifier#check()} for money warnings (issue #320) and {@link FixedCostGoalNotifier#check()} for fixed costs and goals (issue #321). Neither the wait nor any check can stop the next run from being scheduled.
 */
@Component
public class SyncScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(SyncScheduler.class);

    private final BankSyncService sync;
    private final AfterTaxService afterTax;
    private final PrivateExpensesService privateExpenses;
    private final BusinessFixedCostsService businessFixedCosts;
    private final DataProblemNotifier notifier;
    private final MoneyWarningNotifier moneyWarnings;
    private final FixedCostGoalNotifier fixedCostGoals;
    private final FixedCostCatchUp fixedCosts;
    private final Clock clock;
    private final boolean enabled;
    private final LocalTime time;
    private final Duration waitCap;
    private final Duration poll;
    private ScheduledExecutorService executor;
    private ScheduledFuture<?> pending;
    private AutomationSettings settings;
    private List<AfterDailyRun> last = List.of();
    private int queued;
    private BusinessAvailableHistory history;
    private PrivateFreeToSpendHistory privateHistory;

    /** How much longer than the slowest source's own time limit the run waits for a fetch to end. */
    private static final Duration WAIT_EXTRA = Duration.ofSeconds(60);

    /** The longest the daily run and the check after *Sync now* wait for the two fetches: the slower source's time limit plus {@link #WAIT_EXTRA}. */
    static Duration fetchWaitCap(AfterTaxService afterTax, PrivateExpensesService privateExpenses) {
        return afterTax.timeout().compareTo(privateExpenses.timeout()) >= 0 ? afterTax.timeout().plus(WAIT_EXTRA) : privateExpenses.timeout().plus(WAIT_EXTRA);
    }

    /** The same with the business-fixed-costs source (issue #491). */
    static Duration fetchWaitCap(AfterTaxService afterTax, PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts) {
        return slowest(fetchWaitCap(afterTax, privateExpenses), businessFixedCosts.timeout().plus(WAIT_EXTRA));
    }

    @Autowired
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts,
            DataProblemNotifier notifier, MoneyWarningNotifier moneyWarnings, FixedCostGoalNotifier fixedCostGoals, FixedCostCatchUp fixedCosts, Clock clock,
            @Value("${finances.sync.enabled:true}") boolean enabled, @Value("${finances.sync.time:04:30}") String time) {
        this(sync, afterTax, privateExpenses, businessFixedCosts, notifier, moneyWarnings, fixedCostGoals, fixedCosts, clock, enabled, time,
                fetchWaitCap(afterTax, privateExpenses, businessFixedCosts), Duration.ofSeconds(1));
    }

    private static Duration slowest(Duration first, Duration second) {
        return first.compareTo(second) >= 0 ? first : second;
    }

    /** Without a notifier: the run starts the fetches and the bank sync and checks nothing. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, Clock clock, boolean enabled, String time) {
        this(sync, afterTax, privateExpenses, null, null, null, clock, enabled, time, Duration.ZERO, Duration.ofSeconds(1));
    }

    /** With the wait for the fetches given (a test makes it short), and no money-warning check. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier, Clock clock,
            boolean enabled, String time, Duration waitCap, Duration poll) {
        this(sync, afterTax, privateExpenses, notifier, null, null, clock, enabled, time, waitCap, poll);
    }

    /** With the data-problem and money-warning notifiers and the wait for the fetches given, and no fixed-cost and goal check. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier,
            MoneyWarningNotifier moneyWarnings, Clock clock, boolean enabled, String time, Duration waitCap, Duration poll) {
        this(sync, afterTax, privateExpenses, notifier, moneyWarnings, null, clock, enabled, time, waitCap, poll);
    }

    /** With all three notifiers and the wait for the fetches given, and no fixed-cost catch-up. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier,
            MoneyWarningNotifier moneyWarnings, FixedCostGoalNotifier fixedCostGoals, Clock clock, boolean enabled, String time, Duration waitCap,
            Duration poll) {
        this(sync, afterTax, privateExpenses, null, notifier, moneyWarnings, fixedCostGoals, null, clock, enabled, time, waitCap, poll);
    }

    /** With the fixed-cost catch-up too (issue #378), and no business-fixed-costs source. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, DataProblemNotifier notifier,
            MoneyWarningNotifier moneyWarnings, FixedCostGoalNotifier fixedCostGoals, FixedCostCatchUp fixedCosts, Clock clock, boolean enabled,
            String time, Duration waitCap, Duration poll) {
        this(sync, afterTax, privateExpenses, null, notifier, moneyWarnings, fixedCostGoals, fixedCosts, clock, enabled, time, waitCap, poll);
    }

    /** With the business-fixed-costs source too (issue #175), all notifiers and the wait for the fetches given, and no fixed-cost catch-up. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts,
            DataProblemNotifier notifier, MoneyWarningNotifier moneyWarnings, FixedCostGoalNotifier fixedCostGoals, Clock clock, boolean enabled,
            String time, Duration waitCap, Duration poll) {
        this(sync, afterTax, privateExpenses, businessFixedCosts, notifier, moneyWarnings, fixedCostGoals, null, clock, enabled, time, waitCap, poll);
    }

    /** With everything given. */
    SyncScheduler(BankSyncService sync, AfterTaxService afterTax, PrivateExpensesService privateExpenses, BusinessFixedCostsService businessFixedCosts,
            DataProblemNotifier notifier, MoneyWarningNotifier moneyWarnings, FixedCostGoalNotifier fixedCostGoals, FixedCostCatchUp fixedCosts,
            Clock clock, boolean enabled,
            String time, Duration waitCap, Duration poll) {
        this.sync = sync;
        this.afterTax = afterTax;
        this.privateExpenses = privateExpenses;
        this.businessFixedCosts = businessFixedCosts;
        this.notifier = notifier;
        this.moneyWarnings = moneyWarnings;
        this.fixedCostGoals = fixedCostGoals;
        this.fixedCosts = fixedCosts;
        this.waitCap = waitCap;
        this.poll = poll;
        this.clock = clock;
        this.enabled = enabled;
        try {
            this.time = LocalTime.parse(time.strip());
        } catch (DateTimeParseException e) {
            throw new IllegalStateException("finances.sync.time must be a time of day like 04:30.");
        }
    }

    /** Set by Spring (issue #276); a test that builds the scheduler by hand records nothing. */
    @Autowired(required = false)
    void setHistory(BusinessAvailableHistory history) {
        this.history = history;
    }

    /** Set by Spring (issue #601); a test that builds the scheduler by hand records nothing. */
    @Autowired(required = false)
    void setPrivateHistory(PrivateFreeToSpendHistory privateHistory) {
        this.privateHistory = privateHistory;
    }

    /** Records today's Business available and Private free to spend; a failure is logged by its class only and never stops anything else. */
    private void recordHistory(String when) {
        record(history, "Business available", when);
        record(privateHistory, "Private free to spend", when);
    }

    private static void record(DailyHistory recorder, String figure, String when) {
        if (recorder == null) {
            return;
        }
        try {
            recorder.record();
        } catch (RuntimeException e) {
            LOG.warn("Recording {} {} failed ({}).", figure, when, e.getClass().getSimpleName());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void start() {
        if (executor != null || (!enabled && fixedCosts == null)) {
            return;
        }
        if (enabled) {
            recordHistory("at start-up");
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "bank-sync");
            thread.setDaemon(true);
            return thread;
        });
        scheduleNext();
    }

    @PreDestroy
    void stop() {
        ScheduledExecutorService running;
        synchronized (this) {
            running = executor;
            if (running != null) {
                running.shutdownNow();
            }
        }
        if (running != null) {
            ExecutorStop.awaitEnd(running, "bank-sync", ExecutorStop.WAIT); // outside the lock: the running task needs it to end
        }
    }

    /** For tests: stops the daily thread, if it was started, and waits for it to end, so that nothing writes to the data folder once it is removed (#327). */
    boolean stopAndAwait(Duration timeout) throws InterruptedException {
        ScheduledExecutorService running;
        synchronized (this) {
            running = executor;
            if (running != null) {
                running.shutdownNow();
            }
        }
        return running == null || running.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private synchronized void scheduleNext() {
        if (pending != null) {
            pending.cancel(false);
        }
        queued++;
        pending = executor.schedule(this::runOnce, untilNext(clock, time()).toMillis(), TimeUnit.MILLISECONDS);
    }

    /** The time of the daily run: the owner's, else the configured one; also the configured one when the stored one cannot be read, so there is always a next run. */
    public LocalTime time() {
        if (settings == null) {
            return time;
        }
        try {
            return settings.syncTime().orElse(time);
        } catch (RuntimeException e) {
            LOG.warn("The time of the daily run could not be read ({}).", e.getClass().getSimpleName());
            return time;
        }
    }

    /** The time of the configuration, which applies while the owner set none. */
    public LocalTime configuredTime() {
        return time;
    }

    /** Whether the daily run fetches anything ({@code finances.sync.enabled}). */
    public boolean enabled() {
        return enabled;
    }

    /** Settings saved another time: the next run is worked out again. Does nothing when no thread is running. */
    public synchronized void reschedule() {
        if (executor != null && !executor.isShutdown()) {
            scheduleNext();
        }
    }

    /** Set by Spring; a test that builds the scheduler by hand follows the time it gives. */
    @Autowired(required = false)
    void setSettings(AutomationSettings settings) {
        this.settings = settings;
    }

    void runOnce() {
        try {
            if (!enabled) {
                catchUpFixedCosts(null); // the switch is for the sync, the fetches and the checks; a new day still moves the match windows (issue #508)
                return;
            }
            try {
                afterTax.start(AfterTaxService.Trigger.SCHEDULED); // on its own thread: a slow source never delays the bank sync
            } catch (RuntimeException e) {
                LOG.warn("The daily after-tax fetch could not be started ({}).", e.getClass().getSimpleName());
            }
            try {
                privateExpenses.start(PrivateExpensesService.Trigger.SCHEDULED); // the same: its own thread, a slow source delays nothing
            } catch (RuntimeException e) {
                LOG.warn("The daily private-expenses fetch could not be started ({}).", e.getClass().getSimpleName());
            }
            if (businessFixedCosts != null) {
                try {
                    businessFixedCosts.start(BusinessFixedCostsService.Trigger.SCHEDULED); // the same: its own thread
                } catch (RuntimeException e) {
                    LOG.warn("The daily business-fixed-costs fetch could not be started ({}).", e.getClass().getSimpleName());
                }
            }
            SyncSummary summary = null;
            try {
                summary = sync.syncAll(SyncTrigger.SCHEDULED, Map.of());
            } catch (RuntimeException e) {
                LOG.warn("The daily bank sync failed ({}).", e.getClass().getSimpleName());
            }
            catchUpFixedCosts(summary);
            if ((history != null || privateHistory != null) && waitUntil(() -> afterTax.idle() && privateExpenses.idle() && (businessFixedCosts == null || businessFixedCosts.idle()), waitCap, poll)) {
                recordHistory("in the daily run");
            }
            try {
                checkDataProblems();
            } catch (RuntimeException e) {
                LOG.warn("The daily data-problem check failed ({}).", e.getClass().getSimpleName());
            }
        } finally {
            try {
                runLast();
            } finally {
                synchronized (this) {
                    if (executor != null && !executor.isShutdown()) {
                        scheduleNext(); // whatever went wrong above, also when there was no memory left
                    }
                }
            }
        }
    }

    /**
     * Matches the fixed costs and proposes new ones (issue #378), unless the bank sync stored accounts and did both itself. Both steps only
     * add, so running them when nothing changed stores nothing (hard rule 10). A failure never stops the checks or the next run.
     */
    private void catchUpFixedCosts(SyncSummary summary) {
        if (fixedCosts == null || (summary != null && summary.state() == SyncSummary.State.DONE && summary.ok() > 0)) {
            return;
        }
        try {
            fixedCosts.afterChange();
        } catch (RuntimeException e) {
            LOG.warn("The daily fixed-cost catch-up failed ({}).", e.getClass().getSimpleName());
        }
    }

    /** Set by Spring: what the daily run does last (docs/decisions/automatic-backups.md), also when the updates themselves are switched off. */
    @Autowired(required = false)
    void setLast(List<AfterDailyRun> last) {
        this.last = List.copyOf(last);
    }

    private void runLast() {
        if (Thread.currentThread().isInterrupted()) {
            return; // the application stops: what is left is for the next run
        }
        for (AfterDailyRun one : last) {
            try {
                one.afterDailyRun();
            } catch (RuntimeException e) {
                LOG.warn("The last part of the daily run failed ({}).", e.getClass().getSimpleName());
            }
        }
    }

    /** How long until the queued run, for tests: it says that a new time counts at once. */
    public synchronized Duration untilQueued() {
        return Duration.ofMillis(pending.getDelay(TimeUnit.MILLISECONDS));
    }

    /** How many times a next run was queued (a test checks that every run queues the next one, whatever went wrong in it). */
    synchronized int queuedRuns() {
        return queued;
    }

    /**
     * Waits until the fetches are idle (at most {@code waitCap}: a fetch still running is judged the next day), then checks for data problems
     * for money warnings (issue #320) and for fixed costs and goals (issue #321), each in its own try so neither can stop the other. An interrupt (the application is stopping) skips
     * the checks.
     */
    private void checkDataProblems() {
        if (notifier == null && moneyWarnings == null && fixedCostGoals == null) {
            return;
        }
        if (!waitUntil(() -> afterTax.idle() && privateExpenses.idle() && (businessFixedCosts == null || businessFixedCosts.idle()), waitCap, poll)) {
            return;
        }
        if (notifier != null) {
            try {
                notifier.check();
            } catch (RuntimeException e) {
                LOG.warn("The daily data-problem check failed ({}).", e.getClass().getSimpleName());
            }
        }
        if (moneyWarnings != null) {
            try {
                moneyWarnings.check();
            } catch (RuntimeException e) {
                LOG.warn("The daily money-warning check failed ({}).", e.getClass().getSimpleName());
            }
        }
        if (fixedCostGoals != null) {
            try {
                fixedCostGoals.check();
            } catch (RuntimeException e) {
                LOG.warn("The daily fixed-cost and goal check failed ({}).", e.getClass().getSimpleName());
            }
        }
    }

    /** Polls until {@code done} or {@code waitCap} has passed. False only when the thread was interrupted. */
    static boolean waitUntil(BooleanSupplier done, Duration waitCap, Duration poll) {
        long deadline = System.nanoTime() + waitCap.toNanos();
        try {
            while (!done.getAsBoolean() && System.nanoTime() - deadline < 0) {
                Thread.sleep(Math.max(1, poll.toMillis()));
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** How long until the next {@code time} of day: today's when it is still ahead, else tomorrow's. */
    static Duration untilNext(Clock clock, LocalTime time) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        ZonedDateTime next = now.toLocalDate().atTime(time).atZone(clock.getZone());
        if (!next.isAfter(now)) {
            next = now.toLocalDate().plusDays(1).atTime(time).atZone(clock.getZone());
        }
        return Duration.between(now, next);
    }
}
