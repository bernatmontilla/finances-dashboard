package finances.sync;

import finances.money.Money;
import finances.money.SpendingSignals;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The weekly message about everyday spending (docs/decisions/spending-messages.md): whether the seven days before the due moment were more or less than
 * a usual week, and the category furthest above its usual. It is due at the same day and time as the weekly to-do digest and {@link WeeklyDigestScheduler}
 * runs both, but it is a kind of its own with its own switch, because it says something different and one can be wanted without the other.
 *
 * <p>The event is the ISO week of the latest due moment, as for {@link WeeklyDigestNotifier}, so a week is sent at most once and a missed one is made up.
 * The seven days end the day before the due moment, so the days are whole and a message made up later is about the same days. Without a usual week to compare
 * with, or when nothing was spent and nothing usually is, nothing is sent. {@link #check} never throws and logs at most the class of an exception
 * (hard rule 11).
 */
@Component
public class WeeklySpendingNotifier {

    private static final Logger LOG = LoggerFactory.getLogger(WeeklySpendingNotifier.class);

    /** The week and the owner's label of the category furthest above its usual (null when none is). */
    public record Facts(SpendingSignals.Week week, String category) {
    }

    /** Where the facts come from: the real one reads the services, a test hands in fixed ones. */
    interface Source {

        /** The seven days up to and including {@code to}. */
        Facts week(LocalDate to);
    }

    private final NotificationService notifications;
    private final Source source;
    private final Clock clock;

    @Autowired
    WeeklySpendingNotifier(NotificationService notifications, Source source, Clock clock) {
        this.notifications = notifications;
        this.source = source;
        this.clock = clock;
    }

    /**
     * Sends the message of the current week when it is due and not yet sent.
     *
     * @return whether it is worth trying again within the week, as for {@link WeeklyDigestNotifier#check()}
     */
    public boolean check() {
        try {
            if (!notifications.configured() || !notifications.enabled(NotificationKind.WEEKLY_SPENDING)) {
                return false;
            }
            ZonedDateTime due = WeeklyDigestNotifier.latestDue(ZonedDateTime.now(clock), notifications.digestSchedule());
            Facts facts = source.week(due.toLocalDate().minusDays(1));
            SpendingSignals.Week week = facts.week();
            if (week.usualCents().isEmpty() || week.spentCents() == 0 && week.usualCents().getAsLong() == 0) {
                return false;
            }
            Money above = week.above().map(category -> Money.ofCents(category.differenceCents())).orElse(null);
            return notifications.send(NotificationKind.WEEKLY_SPENDING, WeeklyDigestNotifier.subject("weekly_spending", due),
                    NotificationMessages.weeklySpending(week.level().orElseThrow(), week.to(), Money.ofCents(week.spentCents()), Money.ofCents(week.usualCents().getAsLong()),
                            facts.category(), above, week.above().flatMap(SpendingSignals.Above::payee).orElse(null), notifications.includeAmountsAndNames(),
                            !week.complete()))
                    == NotificationService.Outcome.FAILED;
        } catch (RuntimeException e) {
            LOG.warn("The weekly spending check failed ({}).", e.getClass().getSimpleName());
            return true;
        }
    }
}
