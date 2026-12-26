package finances.web;

import finances.accounts.AccountService;
import finances.accounts.BalanceEntry;
import finances.money.BalanceSeries;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.money.Regional;
import finances.money.Runway;
import finances.sync.BusinessRunwayService;
import finances.sync.FreshnessService;
import finances.sync.RunwayService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * What the runway page and the overview line show (issue #127): the figures come from {@code Runway} through {@code RunwayService}; this
 * class only formats them and picks message keys. It adds no amounts, and nothing here logs.
 */
final class RunwayViews {

    private RunwayViews() {
    }

    /**
     * One runway figure: the months as "8.1", or the message key of why there is none ({@code hiddenNames} names the accounts without a
     * balance). {@code stale} says that an account it counts or the spending it rests on is stale (hard rule 9).
     */
    record Figure(String months, String hiddenKey, String shortKey, String hiddenNames, boolean stale) {

        public boolean shown() {
            return months != null;
        }

        public boolean hasNames() {
            return !hiddenNames.isEmpty();
        }
    }

    /** A counted account: its newest balance with its age (null while it has none), and why it is stale. */
    record AccountRow(String name, String kindKey, AccountViews.BalanceView balance, AccountViews.StaleView stale) {

        public boolean hasBalance() {
            return balance != null;
        }
    }

    /** One month-end of the history: {@code savings} is null when it is not known; {@code average} and {@code months} are null without one. */
    record HistoryRow(String month, String end, String savings, String average, int averageMonths, Figure figure) {

        public boolean hasSavings() {
            return savings != null;
        }

        public boolean hasAverage() {
            return average != null;
        }
    }

    /**
     * The page. {@code oldest} is the age of the oldest counted balance, {@code basis} what the spending rests on, {@code staleRows} the
     * counted accounts that are stale, each with its reason. {@code hasInputs} is false when the account figures are not known.
     */
    record Page(boolean hasSavings, boolean hasInvestments, Figure savings, Figure withInvestments, String savingsAmount,
            String investmentsAmount, String average, int averageMonths, String assigned, String assignedInvestments,
            List<AccountRow> accounts, AccountViews.BalanceView oldest, List<AccountRow> staleRows, IncomeViews.Basis basis,
            List<HistoryRow> history, List<MonthlyReviewViews.GapView> gaps, LineChart historyChart) {

        public boolean hasHistoryChart() {
            return historyChart != null;
        }

        public boolean hasAssigned() {
            return assigned != null;
        }

        public boolean hasGaps() {
            return !gaps.isEmpty();
        }

        public boolean hasAverage() {
            return average != null;
        }

        public boolean hasSavingsAmount() {
            return savingsAmount != null;
        }

        public boolean hasInvestmentsAmount() {
            return investmentsAmount != null;
        }

        public boolean hasOldest() {
            return oldest != null;
        }

        public boolean hasStale() {
            return !staleRows.isEmpty();
        }

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean hasAssignedInvestments() {
            return assignedInvestments != null;
        }

        public boolean basisStale() {
            return basis != null && basis.stale() != null;
        }
    }

    /**
     * The business runway (issue #292): the figure with its months, Business available as the headline shows it (its age and stale parts stay
     * visible, hard rule 9), the average payment from the business and what that rests on. {@code stale} covers both inputs.
     */
    record BusinessPage(Figure figure, HeadlineViews.Headline available, String average, int averageMonths, IncomeViews.Basis basis) {

        public boolean hasAverage() {
            return average != null;
        }

        public boolean hasBasis() {
            return basis != null;
        }
    }

    static BusinessPage business(BusinessRunwayService.Estimate estimate, AccountService accounts, FreshnessService freshness) {
        Runway.Result result = estimate.result();
        HeadlineViews.Headline available = HeadlineViews.businessHeadline(estimate.business(), accounts.today(), accounts.zone());
        IncomeViews.Basis basis = IncomeViews.basis(estimate.basis(), accounts.zone(), accounts.today(), BudgetViews.staleOf(accounts, freshness));
        boolean stale = available.hasStale() || (basis != null && basis.stale() != null);
        Figure figure = result.shown() ? new Figure(result.monthsText(), null, null, "", stale)
                : new Figure(null, "runway.business.hidden." + result.status().name().toLowerCase(Locale.ROOT), null, "", stale);
        boolean known = result.months() > 0 && result.status() != Runway.Status.TOO_LARGE;
        return new BusinessPage(figure, available, known ? Money.ofCents(result.averageCents()).format() : null, result.months(), basis);
    }

    static Page page(RunwayService.Estimate estimate, IncomeViews.Basis basis, LocalDate today, ZoneId zone) {
        boolean basisStale = basis != null && basis.stale() != null;
        List<String> unknownBoth = new ArrayList<>(estimate.unknownSavings());
        unknownBoth.addAll(estimate.unknownInvestments());
        Figure savings = figure(estimate.savings(), estimate.unknownSavings(), estimate.savingsStale() || basisStale);
        Figure both = figure(estimate.withInvestments(), unknownBoth, estimate.anyStale() || basisStale);
        List<AccountRow> rows = estimate.lines().stream().map(line -> row(line, today)).toList();
        Optional<LocalDate> oldest = RunwayService.Estimate.oldest(estimate.lines());
        List<AccountRow> staleRows = rows.stream().filter(row -> row.stale() != null).toList();
        boolean goalsOnInvestments = estimate.hasInvestments() && (estimate.assignedToInvestmentGoals() == null || !estimate.assignedToInvestmentGoals().isZero());
        return new Page(estimate.hasSavings(), estimate.hasInvestments(), savings, both, amount(estimate.savingsCents()),
                amount(estimate.investmentsCents()), averageText(estimate),
                estimate.savings().months(), assignedText(estimate.assignedToGoals()),
                goalsOnInvestments ? assignedText(estimate.assignedToInvestmentGoals()) : null, rows,
                oldest.map(day -> AccountViews.balance(new BalanceEntry(0, 0, Money.ofCents(0), day, null), today)).orElse(null), staleRows, basis,
                estimate.history().stream().map(RunwayViews::historyRow).toList(),
                estimate.gaps().stream().map(gap -> gap(gap, zone)).toList(), historyChart(estimate.history()));
    }

    /**
     * The runway at the last month-ends as one line (issue #294), oldest first, in months with one decimal like the figure itself. A month-end
     * with no figure (the savings not known then, no spending to divide by, too large) breaks the line: it is never drawn as zero. Null while
     * fewer than two month-ends have a figure.
     */
    static LineChart historyChart(List<RunwayService.HistoryRow> history) {
        List<RunwayService.HistoryRow> oldestFirst = history.reversed();
        List<BalanceSeries.Segment> segments = new ArrayList<>();
        List<BalanceSeries.Step> open = new ArrayList<>();
        int known = 0;
        for (int i = 0; i < oldestFirst.size(); i++) {
            RunwayService.HistoryRow row = oldestFirst.get(i);
            if (!row.result().shown()) {
                if (!open.isEmpty()) {
                    segments.add(new BalanceSeries.Segment(open));
                    open = new ArrayList<>();
                }
                continue;
            }
            known++;
            LocalDate next = i + 1 < oldestFirst.size() && oldestFirst.get(i + 1).result().shown() ? oldestFirst.get(i + 1).end() : row.end();
            open.add(new BalanceSeries.Step(row.end(), next, row.result().tenths()));
        }
        if (!open.isEmpty()) {
            segments.add(new BalanceSeries.Segment(open));
        }
        return known < 2 ? null : LineChart.ofNumbers(segments, tenths -> Regional.language().decimalText(tenths / 10 + "." + tenths % 10)).orElse(null);
    }

    /** The average spending, shown whenever there is one to show (also while a balance is unknown), also when it is zero or below. */
    private static String averageText(RunwayService.Estimate estimate) {
        Runway.Result result = estimate.savings();
        boolean known = result.months() > 0 && result.status() != Runway.Status.TOO_LARGE;
        return known ? Money.ofCents(result.averageCents()).format() : null;
    }

    /** Why the months of the average may be incomplete, in the words of the average (several months), not of one month. */
    static MonthlyReviewViews.GapView gap(MonthlyReview.Gap gap, ZoneId zone) {
        return switch (gap.why()) {
            case STALE -> new MonthlyReviewViews.GapView("runway.gap.stale", gap.accountName(), null, null);
            case DELIVERED_BEFORE_END -> gap.delivered().isPresent()
                    ? new MonthlyReviewViews.GapView("runway.gap.deliveredBefore", gap.accountName(),
                            DateText.longDate(LocalDate.ofInstant(gap.delivered().get(), zone)), null)
                    : new MonthlyReviewViews.GapView("runway.gap.neverDelivered", gap.accountName(), null, null);
            case STARTS_LATE -> new MonthlyReviewViews.GapView("runway.gap.startsLate", gap.accountName(), DateText.longDate(gap.firstBooked().orElseThrow()),
                    null);
        };
    }

    private static String assignedText(Money assigned) {
        return assigned == null ? null : assigned.format();
    }

    private static String amount(OptionalLong cents) {
        return cents.isPresent() && cents.getAsLong() != Long.MIN_VALUE ? Money.ofCents(cents.getAsLong()).format() : null;
    }

    private static Figure figure(Runway.Result result, List<String> unknown, boolean stale) {
        if (result.shown()) {
            return new Figure(result.monthsText(), null, null, "", stale);
        }
        String status = result.status().name().toLowerCase(Locale.ROOT);
        return new Figure(null, "runway.hidden." + status, "runway.short." + status, String.join(", ", unknown), stale);
    }

    private static AccountRow row(RunwayService.Line line, LocalDate today) {
        AccountViews.BalanceView balance = line.hasBalance()
                ? AccountViews.balance(new BalanceEntry(line.account().id(), line.account().id(), line.balance(), line.date(), null), today)
                : null;
        return new AccountRow(line.account().name(), AccountViews.kindKey(line.account().kind()), balance,
                AccountViews.stale(line.stale().orElse(null)));
    }

    private static HistoryRow historyRow(RunwayService.HistoryRow row) {
        Runway.Result result = row.result();
        String average = result.months() > 0 && result.status() != Runway.Status.TOO_LARGE ? Money.ofCents(result.averageCents()).format() : null;
        return new HistoryRow(row.month().toString(), DateText.longDate(row.end()), amount(row.savingsCents()), average, result.months(),
                figure(result, List.of(), false));
    }

    /** The one-line view shared by the overview and the wealth page (issues #127, #293): null unless a private savings account is in use. */
    static Page line(RunwayService.Estimate estimate, AccountService accounts, FreshnessService freshness) {
        return estimate.hasSavings() ? page(estimate, basis(estimate, accounts, freshness), accounts.today(), accounts.zone()) : null;
    }

    /** The accounts' stale reasons the page and the overview need: what the controllers read once. */
    static IncomeViews.Basis basis(RunwayService.Estimate estimate, AccountService accounts, FreshnessService freshness) {
        return IncomeViews.basis(estimate.basis(), accounts.zone(), accounts.today(), BudgetViews.staleOf(accounts, freshness));
    }
}
