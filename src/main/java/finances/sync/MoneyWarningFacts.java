package finances.sync;

import finances.categories.BudgetService;
import finances.money.Money;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The facts of {@link MoneyWarningNotifier} read from the services the budgets page and the overview use (issue #320): "over" is
 * {@code BudgetProgress.over()} and "warns" is {@link ForecastService#warns}, and "stale" is {@link FreshnessService}'s rule the pages use, never worked out again here. Read only; nothing here logs.
 */
@Component
class MoneyWarningFacts implements MoneyWarningNotifier.Facts {

    private final BudgetService budgets;
    private final HeadlineService headlines;
    private final ForecastService forecasts;
    private final FreshnessService freshness;
    private final MonthlyReviewService reviews;

    MoneyWarningFacts(BudgetService budgets, HeadlineService headlines, ForecastService forecasts, FreshnessService freshness, MonthlyReviewService reviews) {
        this.budgets = budgets;
        this.headlines = headlines;
        this.forecasts = forecasts;
        this.freshness = freshness;
        this.reviews = reviews;
    }

    @Override
    public YearMonth thisMonth() {
        return budgets.thisMonth();
    }

    @Override
    public List<MoneyWarningNotifier.PassedBudget> passedBudgets() {
        BudgetService.BudgetMonth month = budgets.month(budgets.thisMonth());
        // As on the budgets page: the spent figures rest on the accounts of the month's basis.
        boolean stale = FreshnessService.firstStale(month.basis(), freshness.staleOfBasis()) != null;
        return month.rows().stream()
                .filter(row -> row.progress().over() && !row.category().archived())
                .map(row -> new MoneyWarningNotifier.PassedBudget(row.category().id(), row.category().name(), Money.ofCents(-row.progress().leftCents()), stale))
                .toList();
    }

    @Override
    public List<MoneyWarningNotifier.NearBudget> nearBudgets() {
        BudgetService.BudgetMonth month = budgets.month(budgets.thisMonth());
        boolean stale = FreshnessService.firstStale(month.basis(), freshness.staleOfBasis()) != null;
        return month.rows().stream()
                .filter(row -> row.progress().near() && !row.category().archived())
                .map(row -> new MoneyWarningNotifier.NearBudget(row.category().id(), row.category().name(), Money.ofCents(row.progress().leftCents()),
                        Money.ofCents(row.progress().limitCents()), stale))
                .toList();
    }

    @Override
    public List<MoneyWarningNotifier.HighSpending> highSpending() {
        BudgetService.BudgetMonth month = budgets.month(budgets.thisMonth());
        boolean stale = FreshnessService.firstStale(month.basis(), freshness.staleOfBasis()) != null;
        Set<Long> budgeted = month.rows().stream().map(row -> row.category().id()).collect(Collectors.toSet());
        return reviews.high().stream().filter(high -> !budgeted.contains(high.categoryId()))
                .map(high -> new MoneyWarningNotifier.HighSpending(high.categoryId(), high.name(), Money.ofCents(high.spentCents()), Money.ofCents(high.usualCents()), stale))
                .toList();
    }

    @Override
    public MoneyWarningNotifier.Figure freeToSpend() {
        finances.money.BuildUp.Result result = headlines.headlines().privateNumber().result();
        // As on the overview's card: the number rests on a stale part.
        return new MoneyWarningNotifier.Figure(result.shown(), result.total(), result.isStale());
    }

    @Override
    public MoneyWarningNotifier.Figure businessAvailable() {
        finances.money.BuildUp.Result result = headlines.headlines().business().result();
        // As on the overview's card: hidden without an after-tax source, stale when a part it rests on is stale.
        return new MoneyWarningNotifier.Figure(result.shown(), result.total(), result.isStale());
    }

    @Override
    public MoneyWarningNotifier.Forecast forecast() {
        ForecastService.Estimate estimate = forecasts.estimate(headlines.headlines());
        if (!estimate.shown()) {
            return new MoneyWarningNotifier.Forecast(false, false, null, null, false);
        }
        // As on the forecast page: the start balance or what the spending and the dates rest on is stale.
        boolean stale = estimate.startStale() || FreshnessService.firstStale(estimate.basis(), freshness.staleOfBasis()) != null;
        return new MoneyWarningNotifier.Forecast(true, forecasts.warns(estimate), estimate.result().lowest().amount(), estimate.result().lowest().date(),
                stale);
    }
}
