package finances.web;

import finances.accounts.AccountService;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import finances.sync.YearlyReviewService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.DateTimeException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The yearly review page (issue #121), at {@code /yearly-review}: the current year so far by default, {@code ?year=YYYY} for any other. The
 * rules live in {@code YearlyReviewService} and {@code YearlyReview}; this class reads the year, calls them and shows what they say. A year
 * after the current one, or the current year before its first month is over, gets one line and a link to the last year that can be
 * reviewed, no figures. An unreadable year shows its error and no figures, never another year. A GET writes nothing.
 */
@Controller
class YearlyReviewController {

    private final YearlyReviewService reviews;
    private final AccountService accounts;
    private final FreshnessService freshness;

    YearlyReviewController(YearlyReviewService reviews, AccountService accounts, FreshnessService freshness) {
        this.reviews = reviews;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/yearly-review")
    String year(@RequestParam(required = false) String year, Model model, HttpServletResponse response) {
        int current = reviews.thisMonth().getYear();
        int wanted;
        try {
            wanted = year == null || year.isBlank() ? current : readYear(year);
        } catch (DateTimeException e) {
            model.addAttribute("error", "error.yearlyReview.year_invalid");
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return "yearly-review";
        }
        // The last year with a month that is over: the current one, unless it is January and nothing of it is over yet.
        int last = reviews.thisMonth().getMonthValue() == 1 ? current - 1 : current;
        if (wanted > last) {
            model.addAttribute("notOver", YearlyReviewViews.nav(wanted, last));
            return "yearly-review";
        }
        Map<Long, Freshness.Stale> stale = BudgetViews.staleOf(accounts, freshness);
        model.addAttribute("view", YearlyReviewViews.review(reviews.review(wanted, stale), last, accounts.zone(), accounts.today(), stale));
        return "yearly-review";
    }

    /** A year as {@code 2026}: four digits, 0002 to 9998 (the years before and after it are linked and must exist too). */
    private static int readYear(String text) {
        String stripped = text.strip();
        if (!stripped.matches("[0-9]{4}")) {
            throw new DateTimeException("not a year");
        }
        int year = Integer.parseInt(stripped);
        if (year < 2 || year > 9998) {
            throw new DateTimeException("year out of range");
        }
        return year;
    }
}
