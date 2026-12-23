package finances.web;

import finances.accounts.AccountService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import finances.sync.MonthlyReviewService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.Map;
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

    SpendingController(MonthlyReviewService reviews, AccountService accounts, FreshnessService freshness) {
        this.reviews = reviews;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/spending")
    String category(@RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String category, Model model,
            HttpServletResponse response) {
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
            return "spending";
        }
        Map<Long, Freshness.Stale> stale = BudgetViews.staleOf(accounts, freshness);
        MonthlyReviewService.CategoryMonth found = reviews.category(wanted, categoryId(category), stale)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("view", SpendingViews.page(found, current, accounts.zone(), accounts.today(), stale));
        return "spending";
    }

    /** The category of the address; null for {@code none}. Anything else that is not a number is no category at all. */
    private static Long categoryId(String text) {
        if ("none".equals(text.strip())) {
            return null;
        }
        try {
            return Long.valueOf(text.strip());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
