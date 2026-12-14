package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.FixedCostFlag;
import finances.accounts.FixedCostService;
import finances.accounts.FixedCostSummary;
import finances.accounts.Scope;
import finances.categories.CategoryException;
import finances.categories.CategoryService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The fixed costs of each scope as the pages show them (issue #727), with their flags and the stale marks of their accounts. One place builds them, so the
 * fixed costs list, a fixed cost's own page and the To do tab (issue #743) show the same rows and the same decision cards. Nothing here adds or compares amounts.
 */
@Component
class FixedCostGroups {

    private final FixedCostService fixedCosts;
    private final AccountService accounts;
    private final FreshnessService freshness;
    private final CategoryService categories;

    FixedCostGroups(FixedCostService fixedCosts, AccountService accounts, FreshnessService freshness, CategoryService categories) {
        this.fixedCosts = fixedCosts;
        this.accounts = accounts;
        this.freshness = freshness;
        this.categories = categories;
    }

    /** The groups that have something in them, one per scope, private first. */
    List<FixedCostViews.Group> groups(FixedCostSort sort) {
        List<FixedCostViews.Group> groups = new ArrayList<>();
        Map<Long, Freshness.Stale> stale = FixedCostViews.staleOfAll(accounts, freshness);
        Map<Long, List<FixedCostFlag>> flags = flags();
        Set<Long> transfers = fixedCosts.transferCosts();
        for (Scope scope : Scope.values()) {
            FixedCostViews.Group group = groupOf(scope, sort, stale, flags, transfers);
            if (!group.isEmpty()) {
                groups.add(group);
            }
        }
        return groups;
    }

    /** The group of one scope, whether or not it has anything in it. */
    FixedCostViews.Group groupOf(Scope scope, FixedCostSort sort) {
        return groupOf(scope, sort, FixedCostViews.staleOfAll(accounts, freshness), flags(), fixedCosts.transferCosts());
    }

    /** A group with no costs of the owner's own, to hold the notices of the business costs a tool reports (issues #175, #626). */
    FixedCostViews.Group emptyGroup(Scope scope) {
        return FixedCostViews.group(scope, fixedCosts.summary(scope), List.of(), this::accountName, this::categoryName, null, Map.of());
    }

    private Map<Long, List<FixedCostFlag>> flags() {
        return fixedCosts.flags().stream().collect(Collectors.groupingBy(flag -> flag.cost().id()));
    }

    private FixedCostViews.Group groupOf(Scope scope, FixedCostSort sort, Map<Long, Freshness.Stale> stale, Map<Long, List<FixedCostFlag>> flags,
            Set<Long> transfers) {
        FixedCostSummary summary = fixedCosts.summary(scope);
        return FixedCostViews.group(scope, summary, fixedCosts.months(scope), this::accountName, this::categoryName,
                FixedCostViews.basis(summary, accounts.zone(), accounts.today(), stale), flags, sort, fixedCosts.nextMonths(scope),
                fixedCosts.history(scope), transfers);
    }

    private String categoryName(long id) {
        try {
            return categories.category(id).name();
        } catch (CategoryException e) {
            return null;
        }
    }

    private String accountName(long id) {
        return accounts.find(id).map(Account::name).orElse(null);
    }
}
