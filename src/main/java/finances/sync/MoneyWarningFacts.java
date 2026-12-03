package finances.sync;

import finances.categories.BudgetService;
import finances.money.Money;
import java.time.YearMonth;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The facts of {@link MoneyWarningNotifier} read from the services the budgets page and the overview use (issue #320): "over" is
 * {@code BudgetProgress.over()} and "warns" is {@link ForecastService#warns}, never worked out again here. Read only; nothing here logs.
 */
@Component
class MoneyWarningFacts implements MoneyWarningNotifier.Facts {

    private final BudgetService budgets;
    private final HeadlineService headlines;
    private final ForecastService forecasts;

    MoneyWarningFacts(BudgetService budgets, HeadlineService headlines, ForecastService forecasts) {
        this.budgets = budgets;
        this.headlines = headlines;
        this.forecasts = forecasts;
    }

    @Override
    public YearMonth thisMonth() {
        return budgets.thisMonth();
    }

    @Override
    public List<MoneyWarningNotifier.PassedBudget> passedBudgets() {
        return budgets.month(budgets.thisMonth()).rows().stream()
                .filter(row -> row.progress().over() && !row.category().archived())
                .map(row -> new MoneyWarningNotifier.PassedBudget(row.category().id(), row.category().name(), Money.eur(-row.progress().leftCents())))
                .toList();
    }

    @Override
    public MoneyWarningNotifier.Figure freeToSpend() {
        finances.money.BuildUp.Result result = headlines.headlines().privateNumber().result();
        return new MoneyWarningNotifier.Figure(result.shown(), result.total());
    }

    @Override
    public MoneyWarningNotifier.Forecast forecast() {
        ForecastService.Estimate estimate = forecasts.estimate(headlines.headlines());
        if (!estimate.shown()) {
            return new MoneyWarningNotifier.Forecast(false, false, null, null);
        }
        return new MoneyWarningNotifier.Forecast(true, forecasts.warns(estimate), estimate.result().lowest().amount(), estimate.result().lowest().date());
    }
}
