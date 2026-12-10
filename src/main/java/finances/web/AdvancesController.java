package finances.web;

import finances.accounts.AccountService;
import finances.accounts.Scope;
import finances.categories.AdvanceException;
import finances.categories.AdvanceService;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.http.HttpStatus;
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

    /** How many incoming rows the picker lists at most: the newest ones. */
    private static final int CANDIDATES = 50;

    private final AdvanceService advances;
    private final BudgetService budgets;
    private final CategoryService categories;
    private final AccountService accounts;
    private final FreshnessService freshness;

    AdvancesController(AdvanceService advances, BudgetService budgets, CategoryService categories, AccountService accounts,
            FreshnessService freshness) {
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

    /** The incoming rows to pick for one open advance (issue #519); the pick goes to the form of that transaction with the advance filled in. */
    @GetMapping("/advances/{id}/payback")
    String picker(@PathVariable long id, Model model) {
        var advance = advances.openAdvance(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("picker", AdvanceViews.picker(advance, advances.candidatesFor(id, CANDIDATES)));
        return "advance-payback";
    }

    // ----- writing an advance off (issue #517)

    /** The form that writes one open advance off into a private category. */
    @GetMapping("/advances/{id}/write-off")
    String writeOffForm(@PathVariable long id, Model model) {
        showWriteOff(id, null, model);
        return "advance-write-off";
    }

    @PostMapping("/advances/{id}/write-off")
    String writeOff(@PathVariable long id, @RequestParam(defaultValue = "") String category, Model model) {
        try {
            advances.writeOff(id, parse(category));
        } catch (AdvanceException e) {
            if (e.reason() == AdvanceException.Reason.ALREADY_WRITTEN_OFF) {
                return "redirect:/advances#written-off";
            }
            if (e.reason() == AdvanceException.Reason.UNKNOWN_ADVANCE) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            showWriteOff(id, AdvanceViews.errorKey(e.reason()), model);
            return "advance-write-off";
        }
        return "redirect:/advances#written-off";
    }

    @PostMapping("/advances/{id}/write-off/undo")
    String undoWriteOff(@PathVariable long id) {
        advances.writtenOffAdvance(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        advances.undoWriteOff(id);
        return "redirect:/advances";
    }

    private void showWriteOff(long id, String error, Model model) {
        var advance = advances.openAdvance(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("form", AdvanceViews.writeOffForm(advance, CategoryViews.optionsFor(categories.categories(), Scope.PRIVATE, null), error));
    }

    /** The category id typed; 0 (which no category has) when it is not a number, so the service refuses it. */
    private static long parse(String text) {
        try {
            return Long.parseLong(text.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
