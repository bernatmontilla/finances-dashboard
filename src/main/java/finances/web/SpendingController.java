package finances.web;

import finances.accounts.AccountService;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionService;
import finances.categories.BudgetService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import finances.sync.MonthlyReviewService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.Map;
import java.util.function.BiFunction;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * One category of one month, at {@code /spending?month=YYYY-MM&category=<id or none>}: where a category on Today and in the monthly review
 * leads. The counterparties, largest first, and under each its payments. A month that cannot be read or has not begun shows its error and no figures; a
 * category that does not exist is not found. A GET writes nothing.
 */
@Controller
class SpendingController {

    private final MonthlyReviewService reviews;
    private final AccountService accounts;
    private final FreshnessService freshness;
    private final TransactionService transactions;
    private final BudgetService budgets;

    SpendingController(MonthlyReviewService reviews, AccountService accounts, FreshnessService freshness, TransactionService transactions,
            BudgetService budgets) {
        this.budgets = budgets;
        this.reviews = reviews;
        this.accounts = accounts;
        this.freshness = freshness;
        this.transactions = transactions;
    }

    @GetMapping("/spending")
    String category(@RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String category, Model model,
            HttpServletResponse response) {
        return page("spending", month, model, response, (wanted, stale) -> {
            addBudget(model, wanted, category);
            return SpendingViews.page(reviews.category(wanted, categoryId(category), stale)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)), reviews.thisMonth(), accounts.zone(), accounts.today(), stale);
        });
    }

    /** The budget of the category in the month, or that it can get one now; neither for "no category" and for a category of the business. */
    private void addBudget(Model model, YearMonth month, String category) {
        Long id = categoryId(category);
        if (id == null) {
            return;
        }
        BudgetService.BudgetMonth all = budgets.month(month);
        model.addAttribute("budget", all.rows().stream().filter(row -> row.category().id() == id).findFirst()
                .map(row -> BudgetViews.row(row, all.isCurrent(), -1)).orElse(null));
        model.addAttribute("canBudget", all.available().stream().anyMatch(each -> each.id() == id));
    }

    /** The counterparties of everyday spending in every category, the largest first. */
    @GetMapping("/spending/payees")
    String payees(@RequestParam(defaultValue = "") String month, Model model, HttpServletResponse response) {
        return page("spending-payees", month, model, response, (wanted, stale) -> SpendingViews.payees(reviews.payees(wanted, stale), reviews.thisMonth(),
                accounts.zone(), accounts.today(), stale));
    }

    /** One counterparty in every category. It is named by one of its transactions, {@code of}, so that no name is part of an address. */
    @GetMapping("/spending/payee")
    String payee(@RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String of, Model model, HttpServletResponse response) {
        return page("spending-payee", month, model, response, (wanted, stale) -> {
            long named = id(of);
            return SpendingViews.payee(reviews.payee(wanted, counterparty(named), stale), named, reviews.thisMonth(), accounts.zone(), accounts.today(), stale);
        });
    }

    /** The page of a month, or its error when the month cannot be read or has not begun. */
    private String page(String template, String month, Model model, HttpServletResponse response, BiFunction<YearMonth, Map<Long, Freshness.Stale>, Object> view) {
        YearMonth current = reviews.thisMonth();
        YearMonth wanted;
        try {
            wanted = month.isBlank() ? current : MonthlyReviewController.readMonth(month);
        } catch (DateTimeException e) {
            wanted = null;
        }
        if (wanted == null || wanted.isAfter(current)) {
            model.addAttribute("error", wanted == null ? "error.monthlyReview.month_invalid" : "error.spending.month_future");
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return template;
        }
        model.addAttribute("view", view.apply(wanted, BudgetViews.staleOf(accounts, freshness)));
        return template;
    }

    /** The name a transaction shows; one that does not exist, is not private or has no name is not found. */
    private String counterparty(long transactionId) {
        Transaction transaction;
        try {
            transaction = transactions.get(transactionId);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String name = transaction.shownCounterparty();
        if (name == null || name.isBlank() || accounts.get(transaction.accountId()).scope() != Scope.PRIVATE) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return name;
    }

    /** The category of the address; null for {@code none}. Anything else that is not a number is no category at all. */
    private static Long categoryId(String text) {
        if ("none".equals(text.strip())) {
            return null;
        }
        return id(text);
    }

    private static long id(String text) {
        try {
            return Long.parseLong(text.strip());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
