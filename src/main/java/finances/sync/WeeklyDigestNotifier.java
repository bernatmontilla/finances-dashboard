package finances.sync;

import java.time.DayOfWeek;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The weekly to-do digest (issue #322): once a week, at the day and time the owner chose in Settings, how many rows wait in the inbox and how many
 * transfer and fixed-cost proposals wait. Nothing is sent when all three are zero. The counts come from the same services the pages use, so a message
 * and a page cannot disagree; they are counts only, never an amount or a name.
 *
 * <p>The event is the ISO week of the <em>latest due moment that has passed</em> ({@link #latestDue}); {@link NotificationService#send} sends an
 * event once, so a week is sent at most once whatever the number of checks, a restart or a day moved within the week. A week missed while the
 * application was down is made up once, by the check at start-up, and only the latest one: older weeks' counts no longer exist. A failed send
 * stores nothing, so the next check tries again: {@link #check} says when one is needed, and {@link WeeklyDigestScheduler} then checks again within the
 * same week, at growing intervals, until the next due moment takes over (issue #464). {@code check} never throws and logs at most the class of an exception (hard rule 11).
 */
@Component
public class WeeklyDigestNotifier {

    private static final Logger LOG = LoggerFactory.getLogger(WeeklyDigestNotifier.class);

    /** What waits: inbox rows to sort (from the inbox start date), transfer proposals and fixed-cost proposals. */
    public record Counts(long toSort, long transferProposals, long fixedCostProposals) {
        boolean allZero() {
            return toSort == 0 && transferProposals == 0 && fixedCostProposals == 0;
        }
    }

    /** Where the counts come from: the real one reads the services, a test hands in fixed ones. */
    interface Facts {

        Counts counts();
    }

    private final NotificationService notifications;
    private final Facts facts;
    private final Clock clock;

    @Autowired
    WeeklyDigestNotifier(NotificationService notifications, Facts facts, Clock clock) {
        this.notifications = notifications;
        this.facts = facts;
        this.clock = clock;
    }

    /**
     * Sends the digest of the current week when it is due and not yet sent. Never throws. Does nothing without a channel or when nothing waits.
     *
     * @return whether the digest could not be sent or the check itself failed, so that it is worth trying again within the week (issue #464); false when
     *         it was sent, was already sent, is switched off, has no channel or has nothing to say
     */
    public boolean check() {
        try {
            if (!notifications.configured()) {
                return false;
            }
            NotificationService.DigestSchedule schedule = notifications.digestSchedule();
            ZonedDateTime due = latestDue(ZonedDateTime.now(clock), schedule);
            Counts counts = facts.counts();
            if (counts.allZero()) {
                return false;
            }
            return notifications.send(NotificationKind.WEEKLY_DIGEST, subject(due),
                    NotificationMessages.weeklyDigest(counts.toSort(), counts.transferProposals(), counts.fixedCostProposals()))
                    == NotificationService.Outcome.FAILED;
        } catch (RuntimeException e) {
            LOG.warn("The weekly digest check failed ({}).", e.getClass().getSimpleName());
            return true;
        }
    }

    /** The event of a due moment: its ISO week, so a week is one event whatever day and time the owner chose. */
    static String subject(ZonedDateTime due) {
        return subject("weekly_digest", due);
    }

    /** The same for another message that is due at the same moment. */
    static String subject(String what, ZonedDateTime due) {
        return String.format("%s:%d-W%02d", what, due.get(IsoFields.WEEK_BASED_YEAR), due.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    /** The latest due moment that is not after {@code now}: this week's when its day and time have come, else last week's. */
    static ZonedDateTime latestDue(ZonedDateTime now, NotificationService.DigestSchedule schedule) {
        ZoneId zone = now.getZone();
        LocalDateTime candidate = now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.of(schedule.day()))).atTime(schedule.time());
        if (candidate.atZone(zone).isAfter(now)) {
            candidate = candidate.minusWeeks(1);
        }
        return candidate.atZone(zone);
    }

    /** The first due moment after {@code now}. */
    static ZonedDateTime nextDue(ZonedDateTime now, NotificationService.DigestSchedule schedule) {
        ZonedDateTime latest = latestDue(now, schedule);
        return latest.toLocalDateTime().plusWeeks(1).atZone(now.getZone());
    }
}
