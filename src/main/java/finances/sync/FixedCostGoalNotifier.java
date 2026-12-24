package finances.sync;

import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Tells the owner when a fixed cost or a savings goal needs them (issue #321), after each daily sync run: a confirmed fixed cost whose latest charge
 * changed price, one whose charge did not arrive, repeating spending that may be a new one, a savings goal that is under water and one that is past its target date. Every message goes through {@link NotificationService#send},
 * which never throws, checks the owner's switch and sends an event once. The facts, and so the rules (the flags of a fixed cost, what "under water"
 * means), come from the same services the fixed costs page and the goals page use, so a page and a message cannot disagree.
 *
 * <p>Once per event: a price change's subject holds the fixed cost and the charge, a missing charge's the fixed cost and the month of the
 * occurrence, so neither needs stored state. A goal that stays under water is one <em>episode</em> ({@link NotificationService#openGoalEpisode}), whose
 * start is the subject; it ends when the goal is on an account with a balance that covers the shares, or when the goal is reached or removed. A goal
 * whose state is unknown (no balance, paused, on an archived account) sends nothing and ends nothing. A send that failed keeps its episode, so the
 * same event is tried again the next day. A goal past its target date (issue #458) needs no episode: its subject holds the goal and the date, so it is
 * sent once, and a goal moved to a later date that then passes is a new event. Each step is tried on its own, and a failure logs only the step and the class of the exception (hard rule 11).
 */
@Component
public class FixedCostGoalNotifier {

    private static final Logger LOG = LoggerFactory.getLogger(FixedCostGoalNotifier.class);

    private static final String FOUND = "fixed_cost_found:";

    /** A running, confirmed fixed cost whose latest charge differs from its stored amount and was not kept: the charge (a transaction id) and the amounts. */
    public record PriceChange(long fixedCostId, long transactionId, String name, String counterparty, Money charged, Money stored) {
    }

    /** A running, confirmed fixed cost whose expected charge did not arrive: the month and date of the occurrence. */
    public record MissingCharge(long fixedCostId, YearMonth month, String name, String counterparty, LocalDate expected, Money stored) {
    }

    /**
     * An open fixed-cost proposal: its id, the name of the counterparty and what it adds up to in a year. {@code name} is null for a counterparty with a
     * bank account number: that can be a person, and a person's name never leaves (hard rule 7).
     */
    public record Found(long proposalId, String name, Money perYear) {
    }

    /** Where a goal stands: under water, covered, or not known (no balance, paused, no share, on an archived account). */
    public enum GoalState {
        UNDER_WATER, COVERED, UNKNOWN
    }

    /** An open goal (a reached one is not listed): its id, the owner's own label, where it stands, and how much its account is short (null unless under water). */
    public record Goal(long goalId, String name, String accountName, GoalState state, Money shortfall) {
    }

    /** An open goal whose target date has passed and whose balance does not meet its target (issue #458): its id, the owner's own label, the target and its date. */
    public record PastDateGoal(long goalId, String name, String accountName, Money target, LocalDate targetDate) {
    }

    /** Where the facts come from: the real one reads the services, a test hands in fixed ones. */
    interface Facts {

        List<PriceChange> priceChanges();

        List<MissingCharge> missingCharges();

        /** Every open proposal of the fixed costs page; one the owner rejected is not in it. */
        List<Found> found();

        /** Every open goal of every account, reached ones left out. */
        List<Goal> goals();

        /** Every open goal past its target date that is not met, on an account that is not archived (the goals page's {@code pastDate} flag, issue #458). */
        List<PastDateGoal> pastDateGoals();
    }

    private final NotificationService notifications;
    private final Facts facts;

    @Autowired
    FixedCostGoalNotifier(NotificationService notifications, Facts facts) {
        this.notifications = notifications;
        this.facts = facts;
    }

    /** Looks at everything and sends what is due. Never throws. Does nothing without a channel. */
    public void check() {
        try {
            if (!notifications.configured()) {
                return;
            }
        } catch (RuntimeException e) {
            LOG.warn("The fixed-cost and goal check could not start ({}).", e.getClass().getSimpleName());
            return;
        }
        step("price", this::prices);
        step("missing", this::missing);
        step("found", this::found);
        step("goals", this::goals);
        step("pastDate", this::pastDates);
    }

    private void step(String name, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.warn("The fixed-cost and goal check of {} failed ({}).", name, e.getClass().getSimpleName());
        }
    }

    private void prices() {
        for (PriceChange change : facts.priceChanges()) {
            notifications.send(NotificationKind.FIXED_COST_PRICE_CHANGED, "fixed_cost_price:" + change.fixedCostId() + ":" + change.transactionId(),
                    NotificationMessages.fixedCostPriceChanged(change.name(), change.counterparty(), change.charged(), change.stored(), notifications.includeAmountsAndNames()));
        }
    }

    private void missing() {
        for (MissingCharge charge : facts.missingCharges()) {
            notifications.send(NotificationKind.FIXED_COST_MISSING, "fixed_cost_missing:" + charge.fixedCostId() + ":" + charge.month(),
                    NotificationMessages.fixedCostMissing(charge.name(), charge.counterparty(), charge.expected(), charge.stored(), notifications.includeAmountsAndNames()));
        }
    }

    /**
     * One message for all the proposals that are newer than the newest one already told, with that newest one's id as the subject: ids only go up, so
     * a proposal is told once, also after the newest one was rejected or added.
     */
    private void found() {
        long told = notifications.highestSent(NotificationKind.FIXED_COST_FOUND, FOUND);
        List<Found> fresh = facts.found().stream().filter(found -> found.proposalId() > told).sorted(Comparator.comparingLong(Found::proposalId).reversed()).toList();
        if (!fresh.isEmpty()) {
            notifications.send(NotificationKind.FIXED_COST_FOUND, FOUND + fresh.getFirst().proposalId(),
                    NotificationMessages.fixedCostFound(fresh, notifications.includeAmountsAndNames()));
        }
    }

    private void goals() {
        Set<Long> open = new HashSet<>();
        for (Goal goal : facts.goals()) {
            open.add(goal.goalId());
            switch (goal.state()) {
                case UNDER_WATER -> notifications.send(NotificationKind.GOAL_UNDER_WATER,
                        "goal_under_water:" + goal.goalId() + ":" + notifications.openGoalEpisode(goal.goalId()),
                        NotificationMessages.goalUnderWater(goal.name(), goal.accountName(), goal.shortfall(), notifications.includeAmountsAndNames()));
                case COVERED -> notifications.closeGoalEpisode(goal.goalId());
                case UNKNOWN -> {
                    // unknown is not "back above": nothing is sent and an open episode stays open
                }
            }
        }
        notifications.closeGoalEpisodesExcept(open);
    }

    private void pastDates() {
        for (PastDateGoal goal : facts.pastDateGoals()) {
            notifications.send(NotificationKind.GOAL_PAST_DATE, "goal_past_date:" + goal.goalId() + ":" + goal.targetDate(),
                    NotificationMessages.goalPastDate(goal.name(), goal.accountName(), goal.target(), goal.targetDate(), notifications.includeAmountsAndNames()));
        }
    }
}
