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
 * Runs {@link WeeklyDigestNotifier#check()} at the owner's chosen day and time (issue #322), on a thread of its own: its time is the owner's choice, so
 * it does not ride on the daily sync. At start-up it checks once, which makes up a week missed while the application was down (once, for the latest
 * week only); then it schedules itself at the next due moment, reading the day and time from the database each time. Every run schedules the next one,
 * whatever went wrong. {@link #reschedule()} is called after Settings saved another day or time. Gated by {@code finances.sync.enabled}, like the
 * daily sync, so tests and the demo start no thread.
 */
@Component
public class WeeklyDigestScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(WeeklyDigestScheduler.class);

    /** When the schedule cannot be read, the next try. */
    private static final Duration RETRY = Duration.ofHours(1);

    private final WeeklyDigestNotifier notifier;
    private final NotificationService notifications;
    private final Clock clock;
    private final boolean enabled;
    private ScheduledExecutorService executor;
    private ScheduledFuture<?> pending;
    private int queued;

    @Autowired
    WeeklyDigestScheduler(WeeklyDigestNotifier notifier, NotificationService notifications, Clock clock,
            @Value("${finances.sync.enabled:true}") boolean enabled) {
        this.notifier = notifier;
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
    synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    /** Settings saved another day or time: the next run is worked out again. Does nothing when no thread is running. */
    public synchronized void reschedule() {
        if (executor != null && !executor.isShutdown()) {
            scheduleNext();
        }
    }

    /** One check, then the next run is queued whatever happened. */
    void runOnce() {
        try {
            notifier.check();
        } catch (RuntimeException e) {
            LOG.warn("The weekly digest check failed ({}).", e.getClass().getSimpleName());
        } finally {
            synchronized (this) {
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
        } catch (RuntimeException e) {
            LOG.warn("The weekly digest schedule could not be read ({}).", e.getClass().getSimpleName());
            delay = RETRY;
        }
        queued++;
        pending = executor.schedule(this::runOnce, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** How many times a next run was queued (a test checks that every run queues the next one, whatever went wrong in it). */
    synchronized int queuedRuns() {
        return queued;
    }

    /** How long until the next due moment of the schedule: this week's when it is still ahead, else next week's. */
    static Duration untilNext(Clock clock, NotificationService.DigestSchedule schedule) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return Duration.between(now, WeeklyDigestNotifier.nextDue(now, schedule));
    }
}
