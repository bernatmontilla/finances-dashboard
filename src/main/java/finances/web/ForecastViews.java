package finances.web;

import finances.accounts.AccountService;
import finances.accounts.BankBalanceInfo;
import finances.money.Forecast;
import finances.sync.ForecastService;
import finances.sync.FreshnessService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * What the forecast page and the overview warning show (issue #122): the figures come from {@code Forecast} through
 * {@code ForecastService}; this class only formats them and picks message keys. It adds no amounts (it only reads the sign of a figure that
 * was worked out), and nothing here logs.
 */
final class ForecastViews {

    private ForecastViews() {
    }

    /** One thing that changes the balance in a period: a word for what it is, never only a sign or a colour. */
    record LineView(String date, String kindKey, String label, String amount, boolean negative, boolean late, boolean spread,
            boolean noCategory) {
    }

    /** One stretch of days: where it starts and ends, and what is in between. {@code id} is the anchor the lowest point links to. */
    record PeriodView(String id, String end, String start, String balance, boolean balanceNegative, String free, boolean freeNegative,
            List<LineView> lines, boolean lowest) {
        public boolean hasLines() {
            return !lines.isEmpty();
        }
    }

    /**
     * The forecast warning threshold on the settings page (issue #210): {@code plain} is what the owner set, empty when none; {@code effective}
     * is the amount that applies now and {@code configured} the one of the configuration, which applies while none is set.
     */
    record Warning(String plain, String effective, String configured, boolean set) {
    }

    static Warning warning(ForecastService service) {
        java.util.Optional<finances.money.Money> stored = service.stored();
        return new Warning(stored.map(finances.money.Money::plain).orElse(""), service.warnBelow().format(), service.configured().format(),
                stored.isPresent());
    }

    /** What a budget leaves for everyday spending in a month after the fixed costs of its category (issue #383). */
    record TakeView(String category, String month, String left, String fixedCosts) {
    }

    /** The average per month the forecast spends for a category without a budget (issue #506); {@code noCategory} is spending without one. */
    record AverageView(String category, boolean noCategory, String amount) {
    }

    /** The lowest expected balance and when; {@code periodId} is the period that holds that day. */
    record LowestView(String amount, String amountInText, String date, boolean negative, String periodId) {
    }

    /**
     * What the forecast says, or why it says nothing. {@code headline} carries the age of the start balance and every stale account (the
     * same parts as the headline number); {@code basis} what the spending and the dates rest on. {@code stale} says that either is stale.
     */
    record Page(String today, String start, HeadlineViews.Headline headline, IncomeViews.Basis basis, LowestView lowest,
            List<PeriodView> periods, LowestView lowestFree, LineChart chart, HeadlineViews.Hidden hidden, boolean tooLarge, boolean warns, String threshold,
            int averageMonths, List<TakeView> takes, List<String> leftOutTransfers, List<AverageView> averages,
            List<MonthlyReviewViews.GapView> gaps) {

        /** Whether fixed costs that only move money between the counted accounts were left out (issue #481). */
        public boolean hasLeftOut() {
            return !leftOutTransfers.isEmpty();
        }

        /** The names of those fixed costs, one text for the line. */
        public String leftOutNames() {
            return String.join(", ", leftOutTransfers);
        }

        /** Whether some category without a budget is spent from its average (issue #506). */
        public boolean hasAverages() {
            return !averages.isEmpty();
        }

        /** Whether the months behind the averages may be incomplete (issue #505). */
        public boolean hasGaps() {
            return !gaps.isEmpty();
        }

        /** Whether some budget has a fixed cost of its category taken out (issue #383). */
        public boolean hasTakes() {
            return !takes.isEmpty();
        }

        /** Whether the average of categories without a budget rests on at least one full month. */
        public boolean hasAverage() {
            return averageMonths > 0;
        }

        /** The line of the expected balance with its lowest day marked; false when nothing could be drawn. */
        public boolean hasChart() {
            return chart != null;
        }

        /** The overview also warns below a threshold above zero; null when it only warns below zero. */
        public boolean hasThreshold() {
            return threshold != null;
        }


        /** Whether the balance minus the open reservations has a lowest point of its own (issue #209). */
        public boolean hasLowestFree() {
            return lowestFree != null;
        }

        public boolean shown() {
            return lowest != null;
        }

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean hasHidden() {
            return hidden != null;
        }

        public boolean isStale() {
            return headline.hasStale() || (basis != null && basis.stale() != null);
        }
    }

    static Page page(ForecastService service, ForecastService.Estimate estimate, ZoneId zone, LocalDate today,
            Map<Long, BankBalanceInfo> banks, IncomeViews.Basis basis) {
        HeadlineViews.Headline headline = HeadlineViews.privateHeadline(estimate.number(), today, zone, banks);
        String threshold = service.warnBelow().isZero() ? null : service.warnBelow().format();
        if (!estimate.shown()) {
            boolean tooLarge = headline.shown();
            return new Page(DateText.longDate(today), null, headline, basis, null, List.of(), null, null, tooLarge ? null : headline.hidden(), tooLarge, false,
                    threshold, estimate.averageMonths(), List.of(), List.of(), List.of(), List.of());
        }
        Forecast.Result result = estimate.result();
        Forecast.Point lowest = result.lowest();
        Forecast.Period holding = result.periodOf(lowest.date());
        List<PeriodView> periods = result.periods().stream().map(p -> period(p, p == holding, today)).toList();
        return new Page(DateText.longDate(today), estimate.start().format(), headline, basis,
                new LowestView(lowest.amount().format(), lowest.amount().inText(), DateText.longDate(lowest.date()), lowest.amount().isNegative(), periodId(holding)), periods,
                lowestFree(result), LineChart.of(List.of(result.segment()), false, lowest.date(), lowest.amount().cents()).orElse(null), null, false, service.warns(estimate), threshold,
                estimate.averageMonths(),
                estimate.budgetTakes().stream().map(t -> new TakeView(t.category(), DateText.monthAndYear(t.month()), t.left().format(),
                        t.fixedCosts().format())).toList(),
                estimate.notes().leftOutTransfers(),
                estimate.notes().averages().stream().map(a -> new AverageView(a.category(), a.category().isEmpty(), a.average().format())).toList(),
                estimate.notes().gaps().stream().map(gap -> RunwayViews.gap(gap, zone)).toList());
    }

    /** The lowest free-to-spend point (issue #209); its period is the one that holds that day, as for the balance. */
    private static LowestView lowestFree(Forecast.Result result) {
        Forecast.Point lowest = result.freeLowest();
        return new LowestView(lowest.amount().format(), lowest.amount().inText(), DateText.longDate(lowest.date()), lowest.amount().isNegative(),
                periodId(result.periodOf(lowest.date())));
    }

    private static PeriodView period(Forecast.Period period, boolean lowest, LocalDate today) {
        return new PeriodView(periodId(period), DateText.longDate(period.end()), period.start().inText(), period.balance().inText(),
                period.balance().isNegative(), period.free().inText(), period.free().isNegative(), period.lines().stream().map(l -> line(l, today)).toList(), lowest);
    }

    private static LineView line(Forecast.Line line, LocalDate today) {
        return new LineView(DateText.shortDate(line.date(), today), "forecast.kind." + line.kind().name().toLowerCase(java.util.Locale.ROOT),
                line.label(), line.amount().format(), line.amount().isNegative(), line.late(),
                line.kind() == Forecast.Kind.BUDGET || line.kind() == Forecast.Kind.AVERAGE,
                line.kind() == Forecast.Kind.AVERAGE && line.label().isEmpty());
    }

    private static String periodId(Forecast.Period period) {
        return "period-" + period.end();
    }

    /** The accounts' stale reasons the page and the overview need: what {@code ForecastController} reads once. */
    static IncomeViews.Basis basis(ForecastService.Estimate estimate, AccountService accounts, FreshnessService freshness) {
        return IncomeViews.basis(estimate.basis(), accounts.zone(), accounts.today(), BudgetViews.staleOf(accounts, freshness));
    }
}
