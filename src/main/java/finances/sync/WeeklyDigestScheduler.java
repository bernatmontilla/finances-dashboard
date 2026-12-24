package finances.sync;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Runs {@link WeeklyDigestNotifier#check()} and {@link WeeklySpendingNotifier#check()} at the owner's chosen day and time (issue #322), on a thread of its own: its time is the owner's choice, so
 * it does not ride on the daily sync. At start-up it checks once, which makes up a week missed while the application was down (once, for the latest
 * week only); then it schedules itself at the next due moment, reading the day and time from the database each time. Every run schedules the next one,
 * whatever went wrong. A check that failed (the digest could not be sent, issue #464) is tried again within the same week, after 1, 2, 4, 8 and then
 * every 12 hours, until the next due moment, which then takes over and starts again. {@link #reschedule()} is called after Settings saved another day or time. Gated by {@code finances.sync.enabled}, like the
 * daily sync, so tests and the demo start no thread.
 */
@Component
public class WeeklyDigestScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(WeeklyDigestScheduler.class);

    /** When the schedule cannot be read, the next try. */
    private static final Duration RETRY = Duration.ofHours(1);

    private final WeeklyDigestNotifier notifier;
    private final WeeklySpendingNotifier spending;
    private final NotificationService notifications;
    private final Clock clock;
    private final boolean enabled;
    private ScheduledExecutorService executor;
    private ScheduledFuture<?> pending;
    private int queued;
    private int failures;
    private Duration queuedDelay;

    @Autowired
    WeeklyDigestScheduler(WeeklyDigestNotifier notifier, WeeklySpendingNotifier spending, NotificationService notifications, Clock clock,
            @Value("${finances.sync.enabled:true}") boolean enabled) {
        this.notifier = notifier;
        this.spending = spending;
        this.notifications = notifications;
        this.clock = clock;
        this.enabled = enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void start() {
        if (!enabled || executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "weekly-digest");
            thread.setDaemon(true);
            return thread;
        });
        executor.execute(this::runOnce); // the catch-up of a week missed while the application was down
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
            ExecutorStop.awaitEnd(running, "weekly-digest", ExecutorStop.WAIT); // outside the lock: the running task needs it to end
        }
    }

    /** Settings saved another day or time: the next run is worked out again. Does nothing when no thread is running. */
    public synchronized void reschedule() {
        if (executor != null && !executor.isShutdown()) {
            failures = 0;
            scheduleNext();
        }
    }

    /** One check of each message, then the next run is queued whatever happened: the next due moment, or sooner when the check failed. */
    void runOnce() {
        boolean again = true;
        try {
            again = notifier.check() | spending.check(); // both, whatever the first one says
        } catch (RuntimeException e) {
            LOG.warn("The weekly digest check failed ({}).", e.getClass().getSimpleName());
        } finally {
            synchronized (this) {
                failures = again ? failures + 1 : 0;
                if (executor != null && !executor.isShutdown()) {
                    scheduleNext();
                }
            }
        }
    }

    private synchronized void scheduleNext() {
        if (pending != null) {
            pending.cancel(false);
        }
        Duration delay;
        try {
            delay = untilNext(clock, notifications.digestSchedule());
            Duration retry = retryAfter(failures);
            if (failures > 0 && retry.compareTo(delay) < 0) {
                delay = retry;
            } else {
                failures = 0; // the next due moment comes first: it starts again
            }
        } catch (RuntimeException e) {
            LOG.warn("The weekly digest schedule could not be read ({}).", e.getClass().getSimpleName());
            delay = RETRY;
        }
        queued++;
        queuedDelay = delay;
        pending = executor.schedule(this::runOnce, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** How many times a next run was queued (a test checks that every run queues the next one, whatever went wrong in it). */
    synchronized int queuedRuns() {
        return queued;
    }

    /** How long the run that was queued last waits (a test checks that a failed check is retried sooner than the next due moment). */
    synchronized Duration queuedDelay() {
        return queuedDelay;
    }

    /** The wait after the {@code failures}-th failed check in a row: 1, 2, 4, 8 hours and then 12 hours. */
    static Duration retryAfter(int failures) {
        return Duration.ofHours(Math.min(12L, 1L << Math.clamp(failures - 1L, 0, 4)));
    }

    /** How long until the next due moment of the schedule: this week's when it is still ahead, else next week's. */
    static Duration untilNext(Clock clock, NotificationService.DigestSchedule schedule) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return Duration.between(now, WeeklyDigestNotifier.nextDue(now, schedule));
    }
}
