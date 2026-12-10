package finances.web;

import finances.accounts.AccountService;
import finances.categories.AdvanceService;
import finances.categories.BudgetService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Advances page (issue #156): who still owes the owner what, what for, since when, and the total. Money advanced for someone else is a part of
 * a split; linking the money that comes back is done from the incoming transaction ({@code TransactionsController}). The rules and every figure
 * live in {@code AdvanceService}; this class reads them and shows them. Everything on the page rests on synced transactions, so it carries their age
 * and stale mark (hard rule 9), the same basis as the budgets.
 */
@Controller
class AdvancesController {

    /** How many incoming rows the picker lists at most: the newest ones. */
    private static final int CANDIDATES = 50;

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

    /** The incoming rows to pick for one open advance (issue #519); the pick goes to the form of that transaction with the advance filled in. */
    @GetMapping("/advances/{id}/payback")
    String picker(@PathVariable long id, Model model) {
        var advance = advances.openAdvance(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("picker", AdvanceViews.picker(advance, advances.candidatesFor(id, CANDIDATES)));
        return "advance-payback";
    }
}
