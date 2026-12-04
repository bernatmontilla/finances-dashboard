package finances.web;

import finances.accounts.AccountService;
import finances.categories.AdvanceService;
import finances.categories.BudgetService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The Advances page (issue #156): who still owes the owner what, what for, since when, and the total. Money advanced for someone else is a part of
 * a split; linking the money that comes back is done from the incoming transaction ({@code TransactionsController}). The rules and every figure
 * live in {@code AdvanceService}; this class reads them and shows them. Everything on the page rests on synced transactions, so it carries their age
 * and stale mark (hard rule 9), the same basis as the budgets.
 */
@Controller
class AdvancesController {

    private final AdvanceService advances;
    private final BudgetService budgets;
    private final AccountService accounts;
    private final FreshnessService freshness;

    AdvancesController(AdvanceService advances, BudgetService budgets, AccountService accounts, FreshnessService freshness) {
        this.advances = advances;
        this.budgets = budgets;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/advances")
    String page(Model model) {
        Map<Long, Freshness.Stale> stale = BudgetViews.staleOf(accounts, freshness);
        model.addAttribute("view", AdvanceViews.page(advances.advances(), IncomeViews.basis(budgets.basis(), accounts.zone(), accounts.today(), stale)));
        return "advances";
    }
}
