package finances.web;

import finances.accounts.AccountService;
import finances.categories.AdvanceException;
import finances.categories.AdvanceService;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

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
    private final CategoryService categories;

    AdvancesController(AdvanceService advances, BudgetService budgets, AccountService accounts, FreshnessService freshness, CategoryService categories) {
        this.advances = advances;
        this.categories = categories;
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

    /**
     * Linking from the other side (issue #519): the incoming rows that could have paid this advance back. Picking one opens the form of that row
     * ({@code TransactionsController}) with this advance filled in; the rules and the save are the ones of that form.
     */
    @GetMapping("/advances/{id}/payback")
    String pick(@PathVariable long id, Model model) {
        var advance = advances.openAdvance(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("pick", AdvanceViews.pick(advance, advances.candidatesFor(id)));
        return "advance-payback";
    }

    // ----- writing off (issue #517)

    /** The form that writes off what is still open of an advance into a category of private spending. */
    @GetMapping("/advances/{id}/write-off")
    String writeOffForm(@PathVariable long id, Model model) {
        showWriteOff(id, model, 0, null);
        return "advance-write-off";
    }

    @PostMapping("/advances/{id}/write-off")
    String writeOff(@PathVariable long id, @RequestParam(required = false, defaultValue = "0") long category, Model model) {
        try {
            advances.writeOff(id, category);
        } catch (AdvanceException e) {
            if (e.reason() == AdvanceException.Reason.UNKNOWN_ADVANCE) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            showWriteOff(id, model, category, AdvanceViews.errorKey(e.reason()));
            return "advance-write-off";
        }
        return "redirect:/advances#written-off";
    }

    /** Takes a write-off back. Nothing happens for an advance that was not written off. */
    @PostMapping("/advances/{id}/write-off/remove")
    String undoWriteOff(@PathVariable long id) {
        advances.undoWriteOff(id);
        return "redirect:/advances";
    }

    private void showWriteOff(long id, Model model, long chosen, String error) {
        var advance = advances.openAdvance(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("form", AdvanceViews.writeOff(advance, categories.categories(), chosen, error));
    }
}
