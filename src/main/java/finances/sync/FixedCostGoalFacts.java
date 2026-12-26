package finances.sync;

import finances.accounts.AccountGoals;
import finances.accounts.FixedCostFlag;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.SavingsGoal;
import finances.accounts.SavingsGoalService;
import finances.money.Money;
import finances.accounts.SavingsGoalStanding;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The facts of {@link FixedCostGoalNotifier} read from the services the fixed costs page and the goals page use (issue #321): the flags are
 * {@link FixedCostService#flags()} and "under water" is {@code SavingsGoalStanding.underWater()}, never worked out again here. Read only; nothing
 * here logs.
 */
@Component
class FixedCostGoalFacts implements FixedCostGoalNotifier.Facts {

    private final FixedCostService fixedCosts;
    private final SavingsGoalService goals;
    private final FixedCostProposalService proposals;

    FixedCostGoalFacts(FixedCostService fixedCosts, SavingsGoalService goals, FixedCostProposalService proposals) {
        this.proposals = proposals;
        this.fixedCosts = fixedCosts;
        this.goals = goals;
    }

    @Override
    public List<FixedCostGoalNotifier.PriceChange> priceChanges() {
        return fixedCosts.flags().stream()
                .filter(flag -> flag.isPriceChange() && flag.transactionId().isPresent() && flag.charged().isPresent())
                .map(flag -> new FixedCostGoalNotifier.PriceChange(flag.cost().id(), flag.transactionId().get(), flag.cost().name(),
                        flag.cost().counterpartyName(), flag.charged().get(), flag.cost().amount()))
                .toList();
    }

    @Override
    public List<FixedCostGoalNotifier.MissingCharge> missingCharges() {
        return fixedCosts.flags().stream()
                .filter(FixedCostFlag::isMissing)
                .map(flag -> new FixedCostGoalNotifier.MissingCharge(flag.cost().id(), flag.month(), flag.cost().name(), flag.cost().counterpartyName(), flag.expected(),
                        flag.cost().amount()))
                .toList();
    }

    @Override
    public List<FixedCostGoalNotifier.Found> found() {
        return proposals.proposals().stream().map(proposal -> new FixedCostGoalNotifier.Found(proposal.id(), proposal.counterpartyIban() == null ? proposal.name() : null,
                Money.ofCents(proposal.rhythm().yearlyCents(proposal.amount().cents())))).toList();
    }

    @Override
    public List<FixedCostGoalNotifier.Goal> goals() {
        List<FixedCostGoalNotifier.Goal> result = new ArrayList<>();
        for (AccountGoals account : goals.everyAccountWithGoals()) {
            for (SavingsGoalStanding standing : account.open()) {
                SavingsGoal goal = standing.goal();
                boolean known = !account.account().archived() && account.hasBalance() && goal.status() == SavingsGoal.Status.ACTIVE && goal.hasShare();
                FixedCostGoalNotifier.GoalState state = !known ? FixedCostGoalNotifier.GoalState.UNKNOWN
                        : standing.underWater() ? FixedCostGoalNotifier.GoalState.UNDER_WATER : FixedCostGoalNotifier.GoalState.COVERED;
                result.add(new FixedCostGoalNotifier.Goal(goal.id(), goal.name(), account.account().name(), state, state == FixedCostGoalNotifier.GoalState.UNDER_WATER ? account.shortfall() : null));
            }
        }
        return result;
    }

    @Override
    public List<FixedCostGoalNotifier.PastDateGoal> pastDateGoals() {
        List<FixedCostGoalNotifier.PastDateGoal> result = new ArrayList<>();
        for (AccountGoals account : goals.everyAccountWithGoals()) {
            if (account.account().archived()) {
                continue;
            }
            for (SavingsGoalStanding standing : account.open()) {
                if (standing.pastDate() && !standing.targetMet()) {
                    SavingsGoal goal = standing.goal();
                    result.add(new FixedCostGoalNotifier.PastDateGoal(goal.id(), goal.name(), account.account().name(), goal.target(), goal.targetDate()));
                }
            }
        }
        return result;
    }
}
