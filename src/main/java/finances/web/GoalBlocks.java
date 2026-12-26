package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountGoals;
import finances.accounts.AccountService;
import finances.accounts.SavingsGoalService;
import finances.sync.FreshnessService;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The goals of an account as a page shows them (issues #126, #285): the goals page and the wealth page get the same goals with the same
 * balance age and stale mark (hard rule 9). Only reads; nothing here adds or compares amounts.
 */
@Component
class GoalBlocks {

    private final SavingsGoalService goals;
    private final AccountService accounts;
    private final FreshnessService freshness;

    GoalBlocks(SavingsGoalService goals, AccountService accounts, FreshnessService freshness) {
        this.goals = goals;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    /** The goals of an account with its balance age: the same stale call as the account page (hard rule 9). */
    GoalViews.Block block(AccountGoals each) {
        Account account = each.account();
        var newest = accounts.history(account.id()).stream().findFirst().orElse(null);
        return GoalViews.block(each, account.archived() ? null
                : AccountViews.stale(freshness.standing(account, newest).orElse(null)), accounts.zone());
    }

    /**
     * The open goals of the accounts in use, for the wealth page, the monthly review and Today: archived accounts are left out (they are in no figure of that page), and so are
     * accounts with no open goal (reached goals are history and stay on the goals page).
     */
    List<GoalViews.Block> forWealth() {
        return goals.everyAccountWithGoals().stream()
                .filter(each -> !each.account().archived() && !each.open().isEmpty())
                .map(this::block)
                .toList();
    }
}
