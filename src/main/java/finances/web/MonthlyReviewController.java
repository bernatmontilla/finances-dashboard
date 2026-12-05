package finances.web;

import finances.accounts.AccountService;
import finances.accounts.FixedCostService;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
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

/**
 * The monthly review page (issue #120), at {@code /monthly-review}: the review inbox keeps {@code /review}. The last full month by default,
 * {@code ?month=YYYY-MM} for any earlier one. The rules live in {@code MonthlyReviewService} and {@code MonthlyReview}; this class reads the
 * month, calls them and shows what they say. The current month and later ones are not over: one line and a link to the last full month,
 * no figures. An unreadable month shows its error and no figures, never another month. The savings goals (issue #286) are shown as they stand now,
 * with the age of their balance, for every month; the fixed costs (issue #242) and the reservations (issue #243) of the month are {@code reviewOf} of their services. A GET writes nothing.
 */
@Controller
class MonthlyReviewController {

    private final MonthlyReviewService reviews;
    private final AccountService accounts;
    private final FreshnessService freshness;
    private final GoalBlocks goalBlocks;
    private final FixedCostService fixedCosts;
    private final ReservationService reservations;

    MonthlyReviewController(MonthlyReviewService reviews, AccountService accounts, FreshnessService freshness, GoalBlocks goalBlocks,
            FixedCostService fixedCosts, ReservationService reservations) {
        this.reviews = reviews;
        this.accounts = accounts;
        this.freshness = freshness;
        this.goalBlocks = goalBlocks;
        this.fixedCosts = fixedCosts;
        this.reservations = reservations;
    }

    @GetMapping("/monthly-review")
    String month(@RequestParam(required = false) String month, Model model, HttpServletResponse response) {
        YearMonth current = reviews.thisMonth();
        YearMonth wanted;
        try {
            wanted = month == null || month.isBlank() ? current.minusMonths(1) : readMonth(month);
        } catch (DateTimeException e) {
            model.addAttribute("error", "error.monthlyReview.month_invalid");
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return "monthly-review";
        }
        if (!wanted.isBefore(current)) {
            model.addAttribute("notOver", MonthlyReviewViews.nav(wanted, current));
            return "monthly-review";
        }
        Map<Long, Freshness.Stale> stale = BudgetViews.staleOf(accounts, freshness);
        model.addAttribute("view", MonthlyReviewViews.review(reviews.review(wanted, stale), current, accounts.zone(), accounts.today(), stale));
        model.addAttribute("fixedCosts", MonthlyReviewFixedCostViews.view(fixedCosts.reviewOf(Scope.PRIVATE, wanted)));
        model.addAttribute("reservations", MonthlyReviewReservationViews.view(reservations.reviewOf(Scope.PRIVATE, wanted), accounts.zone()));
        // Where the goals stand today, never as of the end of the month: a goal's standing is worked out on read from the newest balance (issue #286).
        model.addAttribute("goalBlocks", goalBlocks.forWealth());
        return "monthly-review";
    }

    /** A month as {@code 2026-06}; a year outside 0001 to 9999 is not read (the neighbouring months and the stored form need four digits). */
    private static YearMonth readMonth(String text) {
        YearMonth month = YearMonth.parse(text.strip());
        if (month.getYear() < 1 || month.getYear() > 9998) {
            throw new DateTimeException("month out of range");
        }
        return month;
    }
}
