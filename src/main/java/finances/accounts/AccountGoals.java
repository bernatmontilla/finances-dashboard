package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;
import java.util.List;

/**
 * The goals of one savings or investment account with what the account holds and what is assigned to them (issue #126). {@code balance}
 * and {@code balanceDate} are null while the account has no balance. {@code assigned} is the sum of what the open goals hold (their
 * shares; a goal without a share takes the whole balance when it is alone, else what is left for it, up to its target); {@code unassigned} is what is left, {@code shortfall} what is missing when the balance is
 * below what is assigned ({@code underWater}). Reached goals are history and hold no share.
 */
public record AccountGoals(Account account, Money balance, LocalDate balanceDate, List<SavingsGoalStanding> open,
        List<SavingsGoalStanding> reached, Money assigned, Money unassigned, Money shortfall, boolean underWater) {

    public boolean hasBalance() {
        return balance != null;
    }

    public boolean hasGoals() {
        return !open.isEmpty() || !reached.isEmpty();
    }
}
