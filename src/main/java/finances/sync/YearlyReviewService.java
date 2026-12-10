package finances.sync;

import finances.accounts.AccountService;
import finances.accounts.FixedCostBasis;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeService;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryService;
import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.MonthlyReview;
import finances.money.YearlyReview;
import java.time.Month;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * The yearly review of the private scope (issue #121, {@code docs/decisions/121-yearly-review.md}): gathers the facts and hands them to
 * {@link YearlyReview}. It adds no rule of its own to summing: spending is read from {@link SpendingService} in one range (the year and the
 * year before), income per month from {@link IncomeService#month}, and the history start and the accounts' facts from
 * {@link MonthlyReviewService}, so every month here is the monthly review's month to the cent. Read only: it stores nothing and logs
 * nothing (hard rule 11).
 */
@Service
public class YearlyReviewService {

    private final IncomeService income;
    private final SpendingService spending;
    private final BudgetService budgets;
    private final AccountService accounts;
    private final CategoryService categories;
    private final MonthlyReviewService monthly;

    YearlyReviewService(IncomeService income, SpendingService spending, BudgetService budgets, AccountService accounts,
            CategoryService categories, MonthlyReviewService monthly) {
        this.income = income;
        this.spending = spending;
        this.budgets = budgets;
        this.accounts = accounts;
        this.categories = categories;
        this.monthly = monthly;
    }

    /**
     * One reviewed year.
     *
     * @param result what {@link YearlyReview} says
     * @param basis what the figures rest on (hard rule 9): the private accounts and the private-expenses account, and their oldest delivery
     */
    public record Review(int year, YearlyReview.Result result, Optional<FixedCostBasis> basis) {
    }

    /** The calendar month of today in the application's own time zone. */
    public YearMonth thisMonth() {
        return budgets.thisMonth();
    }

    /**
     * The last month of the year that is over: December of a past year, else the month before the current one. Before the first month of a
     * year is over (the current year in January) it is before January: there is nothing to review.
     */
    public YearMonth lastMonth(int year) {
        YearMonth december = YearMonth.of(year, Month.DECEMBER);
        YearMonth lastFull = thisMonth().minusMonths(1);
        return lastFull.isBefore(december) ? lastFull : december;
    }

    /**
     * The review of a year whose first month is over (see {@link #lastMonth}). {@code stale} is the stale reason of every account the figures
     * rest on, by account id (the page works it out the way the budgets page does).
     */
    public Review review(int year, Map<Long, Freshness.Stale> stale) {
        YearMonth last = lastMonth(year);
        YearMonth january = YearMonth.of(year, Month.JANUARY);
        Optional<YearMonth> historyStart = monthly.historyStart();
        SpendingService.Spending spent = spending.spending(january.minusYears(1), last);
        List<MonthlyReview.CategoryFacts> facts = new ArrayList<>();
        for (Category category : categories.categories()) {
            facts.add(MonthlyReviewService.facts(category.id(), category.name(), category.archived(), spent));
        }
        Map<YearMonth, Long> incomeByMonth = new HashMap<>();
        Map<YearMonth, Long> otherByMonth = new HashMap<>();
        Map<Long, Map<YearMonth, Long>> expected = new HashMap<>();
        Map<Long, Map<YearMonth, Long>> received = new HashMap<>();
        YearMonth first = historyStart.filter(start -> start.isAfter(january)).orElse(january);
        for (YearMonth month = first; !month.isAfter(last); month = month.plusMonths(1)) {
            if (historyStart.isEmpty()) {
                break;
            }
            IncomeMonth incomeOfMonth = income.month(month);
            incomeByMonth.put(month, incomeOfMonth.allIncome().cents());
            otherByMonth.put(month, incomeOfMonth.otherTotal().cents());
            for (IncomeMonth.SourceMonth source : incomeOfMonth.sources()) {
                long key = source.source().id();
                source.expected().ifPresent(value -> expected.computeIfAbsent(key, k -> new HashMap<>()).put(incomeOfMonth.month(), value.cents()));
                received.computeIfAbsent(key, k -> new HashMap<>()).put(incomeOfMonth.month(), source.received().cents());
            }
        }
        List<YearlyReview.SourceFacts> sources = new ArrayList<>();
        for (var source : income.sources()) {
            long key = source.id();
            // The page of transactions lists the payments of every source but the one the dashboard keeps itself (issue #576).
            sources.add(new YearlyReview.SourceFacts(source.name(), expected.getOrDefault(key, Map.of()), received.getOrDefault(key, Map.of()),
                    source.builtIn() ? 0 : key));
        }
        Optional<FixedCostBasis> basis = budgets.basis();
        YearlyReview.Facts input = new YearlyReview.Facts(year, last, historyStart, facts, MonthlyReviewService.facts(null, "", false, spent),
                incomeByMonth, sources, otherByMonth, monthly.accountFacts(basis, stale), accounts.zone());
        return new Review(year, YearlyReview.review(input), basis);
    }
}
