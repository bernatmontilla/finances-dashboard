package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * Where a goal stands today, worked out on read from the account's newest balance and never stored (issue #126). {@code progress} and
 * {@code balanceDate} are null while the account has no balance: the page then shows no figure, not a zero. {@code monthly} is null
 * unless the goal is active, has a date after today and something is still needed; {@code percent} is null when it cannot be worked out.
 * {@code wholeBalance}: the goal has no share and is the only open one, so it holds all there is; a goal without a share that is not alone is filled
 * in turn. {@code pace} is null when nothing can be said about it.
 */
public record SavingsGoalStanding(SavingsGoal goal, Money progress, LocalDate balanceDate, Money stillNeeded, Integer percent,
        boolean targetMet, Money monthly, boolean pastDate, boolean underWater, boolean wholeBalance, Pace pace) {

    /**
     * How the balance of a savings account grew a month since {@code since}, and when the goal is reached if it goes on like that:
     * {@code reached} is null when it did not grow, or so little that no month can be named; {@code late} is after the month of the target date.
     */
    public record Pace(Money aMonth, LocalDate since, YearMonth reached, boolean late) {
    }

    public boolean hasProgress() {
        return progress != null;
    }

    public boolean hasMonthly() {
        return monthly != null;
    }

    public boolean hasPercent() {
        return percent != null;
    }
}
