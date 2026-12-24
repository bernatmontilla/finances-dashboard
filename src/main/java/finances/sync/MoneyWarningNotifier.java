package finances.sync;

import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Tells the owner when money needs attention (issue #320, covers #195), after each daily sync run: a budget near its limit or past it, a category
 * without a budget that runs well above its usual (docs/decisions/spending-messages.md), Private free to
 * spend and Business available below zero or below the owner's thresholds (issue #439), and the forecast's lowest point below the overview's warning line. Every message goes through
 * {@link NotificationService#send}, which never throws, checks the owner's switch and sends an event once. The facts, and so the rules (what
 * "over" and "warns" mean), come from the same services the budgets page and the overview use, so a page and a message cannot disagree.
 *
 * <p>Once per event: a budget's subject holds its month, so it is sent once a month, for being near its limit (issue #438, the overview's {@code near}
 * rule, which is not over) and again for passing it. A figure that stays below its line is one <em>episode</em>
 * ({@link NotificationService#openEpisode}), whose start is the subject; the episode ends when the figure is shown and back above the line, so a
 * new drop sends again. A hidden figure sends nothing and ends nothing: unknown is not "back above". A send that failed keeps its episode, so the
 * same event is tried again the next day. A figure with a stale part is sent without its amount (issue #463, hard rule 9); the subject does not
 * change with it, so a figure turning fresh later does not send the message again. Each step is tried on its own, and a failure logs only the step and the class of the exception (hard rule 11).
 */
@Component
public class MoneyWarningNotifier {

    private static final Logger LOG = LoggerFactory.getLogger(MoneyWarningNotifier.class);

    /**
     * A budget over its limit this month: its category (an id and the owner's label) and by how much (spent plus committed minus the limit).
     * {@code stale} says that a part the budgets page rests on is stale (issue #463): the message then leaves the amount out.
     */
    public record PassedBudget(long categoryId, String label, Money overBy, boolean stale) {
    }

    /**
     * A budget near its limit this month, not yet over it (issue #438): its category (an id and the owner's label), what is left of the limit (spent
     * plus committed taken off) and the limit. {@code stale} as for {@link PassedBudget}.
     */
    public record NearBudget(long categoryId, String label, Money left, Money limit, boolean stale) {
    }

    /**
     * A category without a budget whose everyday spending runs well above its usual this month: its category (an id and the owner's label), what was
     * spent so far and what usually is by this day. {@code stale} as for {@link PassedBudget}.
     */
    public record HighSpending(long categoryId, String label, Money spent, Money usual, boolean stale) {
    }

    /**
     * Private free to spend: whether there is a figure at all (it is hidden without a balance), the figure, and whether a part of it is stale
     * (issue #463).
     */
    public record Figure(boolean shown, Money total, boolean stale) {
    }

    /**
     * The forecast: whether there is one, whether the overview warns about it, its lowest point with its date, and whether a part it rests on is
     * stale (issue #463).
     */
    public record Forecast(boolean shown, boolean warns, Money lowest, LocalDate on, boolean stale) {
    }

    /** Where the facts come from: the real one reads the services, a test hands in fixed ones. */
    interface Facts {

        YearMonth thisMonth();

        /** The budgets of this month that are over their limit; archived categories left out. */
        List<PassedBudget> passedBudgets();

        /** The budgets of this month that are near their limit and not over it, by the overview's rule; archived categories left out (issue #438). */
        List<NearBudget> nearBudgets();

        /** The categories that run well above their usual this month; those with a budget this month left out, whose own warnings cover them. */
        List<HighSpending> highSpending();

        Figure freeToSpend();

        /** Business available (issue #439): shown only with an after-tax source, as on the overview. */
        Figure businessAvailable();

        Forecast forecast();
    }

    private final NotificationService notifications;
    private final Facts facts;

    @Autowired
    MoneyWarningNotifier(NotificationService notifications, Facts facts) {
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
            LOG.warn("The money-warning check could not start ({}).", e.getClass().getSimpleName());
            return;
        }
        step("budgets", this::budgets);
        step("budgets-near", this::nearBudgets);
        step("spending-high", this::highSpending);
        step("free-to-spend", this::freeToSpend);
        step("business-available", this::businessAvailable);
        step("forecast", this::forecast);
    }

    private void step(String name, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.warn("The money-warning check of {} failed ({}).", name, e.getClass().getSimpleName());
        }
    }

    private void budgets() {
        YearMonth month = facts.thisMonth();
        for (PassedBudget budget : facts.passedBudgets()) {
            notifications.send(NotificationKind.BUDGET_PASSED, "budget:" + budget.categoryId() + ":" + month,
                    NotificationMessages.budgetPassed(budget.label(), budget.overBy(), notifications.includeAmountsAndNames() && !budget.stale(),
                            budget.stale()));
        }
    }

    private void nearBudgets() {
        YearMonth month = facts.thisMonth();
        for (NearBudget budget : facts.nearBudgets()) {
            notifications.send(NotificationKind.BUDGET_NEAR, "budget_near:" + budget.categoryId() + ":" + month,
                    NotificationMessages.budgetNear(budget.label(), budget.left(), budget.limit(), notifications.includeAmountsAndNames() && !budget.stale(),
                            budget.stale()));
        }
    }

    private void highSpending() {
        YearMonth month = facts.thisMonth();
        for (HighSpending high : facts.highSpending()) {
            notifications.send(NotificationKind.SPENDING_HIGH, "spending_high:" + high.categoryId() + ":" + month,
                    NotificationMessages.spendingHigh(high.categoryId(), high.label(), month, high.spent(), high.usual(),
                            notifications.includeAmountsAndNames() && !high.stale(), high.stale()));
        }
    }

    private void freeToSpend() {
        Figure figure = facts.freeToSpend();
        if (!figure.shown()) {
            return;
        }
        long cents = figure.total().cents();
        if (cents < 0 || cents < notifications.freeToSpendBelow().cents()) {
            notifications.send(NotificationKind.FREE_TO_SPEND_LOW, "free_to_spend:" + notifications.openEpisode(NotificationKind.FREE_TO_SPEND_LOW),
                    NotificationMessages.freeToSpendLow(figure.total(), notifications.includeAmountsAndNames() && !figure.stale(), figure.stale()));
        } else {
            notifications.closeEpisode(NotificationKind.FREE_TO_SPEND_LOW);
        }
    }

    private void businessAvailable() {
        Figure figure = facts.businessAvailable();
        if (!figure.shown()) {
            return;
        }
        long cents = figure.total().cents();
        if (cents < 0 || cents < notifications.businessAvailableBelow().cents()) {
            notifications.send(NotificationKind.BUSINESS_AVAILABLE_LOW,
                    "business_available:" + notifications.openEpisode(NotificationKind.BUSINESS_AVAILABLE_LOW),
                    NotificationMessages.businessAvailableLow(figure.total(), notifications.includeAmountsAndNames() && !figure.stale(), figure.stale()));
        } else {
            notifications.closeEpisode(NotificationKind.BUSINESS_AVAILABLE_LOW);
        }
    }

    private void forecast() {
        Forecast forecast = facts.forecast();
        if (!forecast.shown()) {
            return;
        }
        if (forecast.warns()) {
            notifications.send(NotificationKind.FORECAST_LOW, "forecast:" + notifications.openEpisode(NotificationKind.FORECAST_LOW),
                    NotificationMessages.forecastLow(forecast.lowest(), forecast.on(), notifications.includeAmountsAndNames() && !forecast.stale(),
                            forecast.stale()));
        } else {
            notifications.closeEpisode(NotificationKind.FORECAST_LOW);
        }
    }
}
