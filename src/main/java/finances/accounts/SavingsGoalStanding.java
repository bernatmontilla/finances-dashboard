package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * Where a goal stands today, worked out on read from the account's newest balance and never stored (issue #126). {@code progress} and
 * {@code balanceDate} are null while the account has no balance: the page then shows no figure, not a zero. {@code monthly} is null
 * unless the goal is active, has a date after today and something is still needed; {@code percent} is null when it cannot be worked out.
 */
public record SavingsGoalStanding(SavingsGoal goal, Money progress, LocalDate balanceDate, Money stillNeeded, Integer percent,
        boolean targetMet, Money monthly, boolean pastDate, boolean underWater) {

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
