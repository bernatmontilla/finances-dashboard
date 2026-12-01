package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountGoals;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.BalanceEntry;
import finances.accounts.FixedCostBasis;
import finances.accounts.Kind;
import finances.accounts.SavingsGoalService;
import finances.accounts.Scope;
import finances.categories.BudgetService;
import finances.categories.SpendingService;
import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.money.Runway;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.stereotype.Service;

/**
 * Runway of the private savings (issue #127, {@code docs/decisions/127-runway.md}): gathers the facts and hands them to {@link Runway},
 * where the rules are. It decides only <i>which</i> facts count: the newest balances of the active private savings accounts (and, for the
 * second figure, of the active private investment accounts), and the spending of {@link SpendingService}, the one calculation the budgets
 * and the reviews read too, so runway never has a figure of its own. How old a figure is, and why it is stale, is what the sources already
 * say (hard rule 9): no new rule. Read only: it stores nothing, asks nobody for anything, and logs nothing (hard rule 11).
 */
@Service
public class RunwayService {

    /** How many month-ends the history lists. */
    public static final int HISTORY_MONTHS = 12;

    private final AccountService accounts;
    private final SpendingService spending;
    private final MonthlyReviewService reviews;
    private final FreshnessService freshness;
    private final SavingsGoalService goals;
    private final BudgetService budgets;

    RunwayService(AccountService accounts, SpendingService spending, MonthlyReviewService reviews, FreshnessService freshness,
            SavingsGoalService goals, BudgetService budgets) {
        this.accounts = accounts;
        this.spending = spending;
        this.reviews = reviews;
        this.freshness = freshness;
        this.goals = goals;
        this.budgets = budgets;
    }

    /** One counted account with its newest balance ({@code balance} and {@code date} are null while it has none) and why it is stale. */
    public record Line(Account account, Money balance, LocalDate date, Optional<Freshness.Stale> stale) {

        public boolean hasBalance() {
            return balance != null;
        }
    }

    /**
     * One of the last twelve month-ends: what the savings were then ({@code savingsCents} is empty when an account had no value on that
     * day) and the runway they gave against the months before. The table counts the savings accounts in use now.
     */
    public record HistoryRow(YearMonth month, LocalDate end, OptionalLong savingsCents, Runway.Result result) {
    }

    /**
     * Everything the runway page and the overview line show. {@code savings} and {@code withInvestments} are the two figures;
     * {@code savingsCents} and {@code investmentsCents} are the inputs (empty when a counted account has no balance, and the names of those
     * accounts are in {@code unknownSavings} and {@code unknownInvestments}). {@code assignedToGoals} is what open goals hold on the savings
     * accounts (null when the sum does not fit): it is shown, never subtracted. {@code basis} is what the spending rests on, as on the budgets
     * page. {@code gaps} are the reasons the months of the average may be incomplete (an account whose first transaction is after the start of
     * the averaged months, or whose latest delivery is before the end of the last one): the average may then be too low and runway too high.
     */
    public record Estimate(YearMonth thisMonth, LocalDate today, boolean hasSavings, boolean hasInvestments, Runway.Result savings,
            Runway.Result withInvestments, OptionalLong savingsCents, OptionalLong investmentsCents, List<String> unknownSavings,
            List<String> unknownInvestments, Money assignedToGoals, Money assignedToInvestmentGoals, List<Line> lines, List<HistoryRow> history,
            Optional<FixedCostBasis> basis, List<MonthlyReview.Gap> gaps) {

        /** The accounts of the savings figure. */
        public List<Line> savingsLines() {
            return lines.stream().filter(line -> line.account().kind() == Kind.SAVINGS).toList();
        }

        /** The investment accounts. */
        public List<Line> investmentLines() {
            return lines.stream().filter(line -> line.account().kind() == Kind.INVESTMENT).toList();
        }

        /** Whether an account of the savings figure is stale. */
        public boolean savingsStale() {
            return savingsLines().stream().anyMatch(line -> line.stale().isPresent());
        }

        /** Whether any counted account is stale (the second figure rests on all of them). */
        public boolean anyStale() {
            return lines.stream().anyMatch(line -> line.stale().isPresent());
        }

        /** The oldest balance date of the given lines, empty when none has a balance. */
        public static Optional<LocalDate> oldest(List<Line> lines) {
            return lines.stream().filter(Line::hasBalance).map(Line::date).min(Comparator.naturalOrder());
        }
    }

    public Estimate estimate() {
        return estimate(true);
    }

    /** The same; {@code withHistory} false leaves out the twelve month-ends, which the overview line does not show. */
    public Estimate estimate(boolean withHistory) {
        LocalDate today = accounts.today();
        YearMonth thisMonth = reviews.thisMonth();
        List<AccountSummary> active = accounts.list(false);
        List<Line> lines = new ArrayList<>();
        for (AccountSummary summary : active) {
            Account account = summary.account();
            if (account.scope() != Scope.PRIVATE || (account.kind() != Kind.SAVINGS && account.kind() != Kind.INVESTMENT)) {
                continue;
            }
            BalanceEntry latest = summary.latest().orElse(null);
            lines.add(new Line(account, latest == null ? null : latest.amount(), latest == null ? null : latest.date(),
                    freshness.standing(account, latest)));
        }
        lines.sort(Comparator.comparing((Line line) -> line.account().name().toLowerCase(Locale.ROOT)).thenComparingLong(line -> line.account().id()));
        List<Line> savingsLines = lines.stream().filter(line -> line.account().kind() == Kind.SAVINGS).toList();
        List<Line> investmentLines = lines.stream().filter(line -> line.account().kind() == Kind.INVESTMENT).toList();
        boolean hasSavings = !savingsLines.isEmpty();
        Optional<FixedCostBasis> basis = budgets.basis();
        if (!hasSavings) {
            return new Estimate(thisMonth, today, false, !investmentLines.isEmpty(), Runway.tooLarge(0), Runway.tooLarge(0), OptionalLong.empty(),
                    OptionalLong.empty(), List.of(), List.of(), Money.eur(0), Money.eur(0), lines, List.of(), basis, List.of());
        }
        Optional<YearMonth> historyStart = reviews.historyStart();
        int n = MonthlyReview.averageMonths(thisMonth, historyStart);
        List<String> unknownSavings = unknown(savingsLines);
        List<String> unknownInvestments = unknown(investmentLines);
        OptionalLong savingsCents = sum(savingsLines);
        OptionalLong investmentsCents = sum(investmentLines);
        OptionalLong both = savingsCents.isPresent() && investmentsCents.isPresent() ? add(savingsCents.getAsLong(), investmentsCents.getAsLong())
                : OptionalLong.empty();
        Map<YearMonth, Long> totals;
        boolean overflow = false;
        try {
            totals = Runway.monthlyTotals(spending.spending(thisMonth.minusMonths(2L * HISTORY_MONTHS), thisMonth.minusMonths(1)).spent());
        } catch (ArithmeticException e) {
            totals = Map.of();
            overflow = true;
        }
        Runway.Result savingsResult = overflow ? Runway.tooLarge(n) : Runway.of(savingsCents, totals, thisMonth, n);
        Runway.Result bothResult = overflow ? Runway.tooLarge(n) : Runway.of(both, totals, thisMonth, n);
        // A sum of cents that does not fit is a known input that cannot be shown: "too large", never a wrong figure.
        boolean savingsOverflow = savingsCents.isPresent() && savingsCents.getAsLong() == Long.MIN_VALUE;
        boolean investmentsOverflow = investmentsCents.isPresent() && investmentsCents.getAsLong() == Long.MIN_VALUE;
        if (savingsOverflow) {
            savingsResult = Runway.tooLarge(n);
        }
        if (savingsOverflow || investmentsOverflow || (savingsCents.isPresent() && investmentsCents.isPresent() && both.isEmpty())) {
            bothResult = Runway.tooLarge(n);
        }
        List<MonthlyReview.Gap> gaps = n == 0 ? List.of() : gaps(thisMonth, n, basis);
        return new Estimate(thisMonth, today, true, !investmentLines.isEmpty(), savingsResult, bothResult, savingsCents, investmentsCents,
                unknownSavings, unknownInvestments, assigned(savingsLines), assigned(investmentLines), lines,
                overflow || !withHistory ? List.of() : history(savingsLines, totals, thisMonth, historyStart), basis, gaps);
    }

    /**
     * Why the months of the average may be incomplete. The stale accounts are shown with their own reasons, so only the other two reasons
     * of {@link MonthlyReview#gaps} are asked for; and the first month of the history is allowed to be partial (history starts on the day of
     * the first row), so an account counts as starting late only when whole months of the average come before its first transaction.
     */
    private List<MonthlyReview.Gap> gaps(YearMonth thisMonth, int n, Optional<FixedCostBasis> basis) {
        YearMonth first = thisMonth.minusMonths(n);
        LocalDate wholeMonthsFrom = first.plusMonths(1).atDay(1);
        return MonthlyReview.gaps(first, thisMonth.minusMonths(1), reviews.accountFacts(basis, Map.of()), accounts.zone()).stream()
                .filter(gap -> gap.why() != MonthlyReview.Why.STARTS_LATE || !gap.firstBooked().orElseThrow().isBefore(wholeMonthsFrom)).toList();
    }

    private static List<String> unknown(List<Line> lines) {
        return lines.stream().filter(line -> !line.hasBalance()).map(line -> line.account().name()).toList();
    }

    /** The sum of the newest balances; empty when one has none. A sum that does not fit gives {@link Long#MIN_VALUE}. */
    private static OptionalLong sum(List<Line> lines) {
        long total = 0;
        try {
            for (Line line : lines) {
                if (!line.hasBalance()) {
                    return OptionalLong.empty();
                }
                total = Math.addExact(total, line.balance().cents());
            }
        } catch (ArithmeticException e) {
            return OptionalLong.of(Long.MIN_VALUE);
        }
        return OptionalLong.of(total);
    }

    private static OptionalLong add(long a, long b) {
        try {
            return OptionalLong.of(Math.addExact(a, b));
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
    }

    /** What the open goals of these accounts hold (a figure shown beside runway, never taken from it); null when the sum does not fit. */
    private Money assigned(List<Line> lines) {
        long total = 0;
        try {
            for (Line line : lines) {
                AccountGoals goalsOfAccount = goals.ofAccount(line.account());
                if (goalsOfAccount.assigned().cents() == Long.MAX_VALUE) { // the goal service's mark for a sum that did not fit
                    return null;
                }
                total = Math.addExact(total, goalsOfAccount.assigned().cents());
            }
        } catch (ArithmeticException e) {
            return null;
        }
        return Money.eur(total);
    }

    /**
     * The last twelve month-ends, newest first. Savings at the end of a month are each account's balance of that day, carried the way the
     * balance chart carries it ({@link BalanceSeries}); a day without one makes the row "not known", never zero. The average of a row is
     * over the full months up to and including that month, at most twelve.
     */
    private List<HistoryRow> history(List<Line> savingsLines, Map<YearMonth, Long> totals, YearMonth thisMonth, Optional<YearMonth> historyStart) {
        Map<Long, List<BalanceSeries.DayValue>> days = new HashMap<>();
        for (Line line : savingsLines) {
            days.put(line.account().id(), accounts.dailyHistory(line.account().id()).stream()
                    .map(entry -> new BalanceSeries.DayValue(entry.date(), entry.amount().cents())).toList());
        }
        List<HistoryRow> rows = new ArrayList<>();
        for (int back = 1; back <= HISTORY_MONTHS; back++) {
            YearMonth month = thisMonth.minusMonths(back);
            LocalDate end = month.atEndOfMonth();
            OptionalLong savings = savingsAt(savingsLines, days, end);
            int n = MonthlyReview.averageMonths(month.plusMonths(1), historyStart);
            rows.add(new HistoryRow(month, end, savings, Runway.of(savings, totals, month.plusMonths(1), n)));
        }
        return List.copyOf(rows);
    }

    /** The sum of what each account was worth on {@code day}; empty when one had no value then or the sum does not fit. */
    private OptionalLong savingsAt(List<Line> savingsLines, Map<Long, List<BalanceSeries.DayValue>> days, LocalDate day) {
        long total = 0;
        for (Line line : savingsLines) {
            List<BalanceSeries.DayValue> values = days.get(line.account().id());
            if (values.isEmpty()) {
                return OptionalLong.empty();
            }
            OptionalLong value = valueOn(BalanceSeries.of(values, day, freshness.limitDays(line.account())), day);
            if (value.isEmpty()) {
                return OptionalLong.empty();
            }
            try {
                total = Math.addExact(total, value.getAsLong());
            } catch (ArithmeticException e) {
                return OptionalLong.empty();
            }
        }
        return OptionalLong.of(total);
    }

    /** What the line shows on {@code day}: of the steps that cover it, the one that starts last (a new balance replaces the old on its day). */
    private static OptionalLong valueOn(List<BalanceSeries.Segment> segments, LocalDate day) {
        BalanceSeries.Step found = null;
        for (BalanceSeries.Segment segment : segments) {
            for (BalanceSeries.Step step : segment.steps()) {
                if (!day.isBefore(step.from()) && !day.isAfter(step.to()) && (found == null || step.from().isAfter(found.from()))) {
                    found = step;
                }
            }
        }
        return found == null ? OptionalLong.empty() : OptionalLong.of(found.cents());
    }
}
