package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.BalanceEntry;
import finances.accounts.DebtService;
import finances.accounts.DebtTerms;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.money.BalanceSeries;
import finances.money.DebtSchedule;
import finances.money.DebtTotal;
import finances.money.Freshness;
import finances.money.InvestmentResult;
import finances.money.InvestmentTotal;
import finances.money.Money;
import finances.money.NetWorth;
import finances.money.PutInSeries;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.stereotype.Service;

/**
 * The wealth page (issue #265, {@code docs/decisions/265-wealth-page.md}): gathers the facts and hands them to {@link NetWorth}, where the
 * rules are. It decides only <i>which</i> facts count: the newest balance of every active account (both scopes, all four kinds; archived
 * accounts and the bookkeeping account never), and for the history each account's daily balances carried the way the account chart
 * carries them ({@link BalanceSeries}). How old a figure is and why it is stale is what the sources already say (hard rule 9). Read only:
 * it stores nothing, asks nobody for anything, and logs nothing (hard rule 11).
 */
@Service
public class NetWorthService {

    private final AccountService accounts;
    private final FreshnessService freshness;
    private final InvestmentService investments;
    private final DebtService debts;

    NetWorthService(AccountService accounts, FreshnessService freshness, InvestmentService investments, DebtService debts) {
        this.accounts = accounts;
        this.freshness = freshness;
        this.investments = investments;
        this.debts = debts;
    }

    /** One counted account with its newest balance ({@code balance} and {@code date} are null while it has none) and why it is stale. */
    public record Line(Account account, Money balance, LocalDate date, Optional<Freshness.Stale> stale) {

        public boolean hasBalance() {
            return balance != null;
        }

        public boolean debt() {
            return account.kind() == Kind.DEBT;
        }
    }

    /**
     * The value of all investment accounts together over time and the amount put in (issue #333): the value is {@link NetWorth#overTime}
     * over those accounts (a day without a current value for every one is a break, never zero), the put in is the flows of all of them
     * added up as {@link PutInSeries} draws one account's. The gap between the two lines is the gain; no figure is worked out here.
     * {@code putIn} is empty when there are no flows or the running total does not fit.
     */
    public record InvestmentsOverTime(NetWorth.History value, Optional<BalanceSeries.Segment> putIn) {
    }

    /** The total gain or loss of the investment accounts of one scope (issue #332), worked out by the same {@link InvestmentTotal}. */
    public record ScopeInvestments(Scope scope, InvestmentTotal.Outcome outcome) {
    }

    /**
     * What the wealth page shows: the counted accounts, today's figures, the history, the total gain or loss of the investment accounts and
     * the debt figures ({@code debts} has no debt in it when there is no debt account). {@code debtsLinked} says a payment is linked to
     * some debt (issue #287): its interest figures follow the linked payments, and the page says so. {@code debtsAssumed} names, per debt account
     * that has any (issue #563), the months that took the monthly payment of the terms because no payment was linked, oldest first: the same
     * months its account page names.
     */
    public record Wealth(LocalDate today, List<Line> lines, NetWorth.Today figures, NetWorth.History history, InvestmentTotal.Outcome investments,
            List<ScopeInvestments> investmentsByScope, InvestmentsOverTime investmentsOverTime, DebtTotal.Outcome debts, boolean debtsLinked,
            Map<Long, List<YearMonth>> debtsAssumed) {

        /** The oldest balance date of the counted accounts, empty when none has a balance. */
        public Optional<LocalDate> oldest() {
            return lines.stream().filter(Line::hasBalance).map(Line::date).min(Comparator.naturalOrder());
        }

        public boolean anyStale() {
            return lines.stream().anyMatch(line -> line.stale().isPresent());
        }
    }

    /**
     * Today's net worth only (issue #307): what the overview shows, without the daily history and the debt schedules the wealth page also
     * loads. It counts the same lines and calls the same {@link NetWorth#today}, so the two figures cannot differ.
     */
    public record Glance(LocalDate today, List<Line> lines, NetWorth.Today figures) {

        /** The oldest balance date of the counted accounts, empty when none has a balance. */
        public Optional<LocalDate> oldest() {
            return lines.stream().filter(Line::hasBalance).map(Line::date).min(Comparator.naturalOrder());
        }

        public boolean anyStale() {
            return lines.stream().anyMatch(line -> line.stale().isPresent());
        }
    }

    public Glance today() {
        List<Line> lines = countedLines();
        return new Glance(accounts.today(), List.copyOf(lines), NetWorth.today(items(lines)));
    }

    public Wealth wealth() {
        LocalDate today = accounts.today();
        List<Line> lines = countedLines();
        List<NetWorth.Item> items = items(lines);
        List<NetWorth.Line> series = new ArrayList<>();
        List<NetWorth.Line> investmentSeries = new ArrayList<>();
        List<InvestmentResult.Flow> allFlows = new ArrayList<>();
        List<DebtTotal.Item> debtItems = new ArrayList<>();
        boolean linked = false;
        Map<Long, List<YearMonth>> assumed = new LinkedHashMap<>();
        for (Line line : lines) {
            List<BalanceEntry> days = accounts.dailyHistory(line.account().id());
            List<BalanceSeries.DayValue> values = days.stream().map(entry -> new BalanceSeries.DayValue(entry.date(), entry.amount().cents())).toList();
            NetWorth.Line netLine = new NetWorth.Line(line.debt(), BalanceSeries.of(values, today, freshness.limitDays(line.account())));
            series.add(netLine);
            if (line.account().kind() == Kind.INVESTMENT) {
                investmentSeries.add(netLine);
                investments.flows(line.account().id()).forEach(flow -> allFlows.add(new InvestmentResult.Flow(flow.date(), flow.amount().cents())));
            }
            if (line.debt()) {
                List<DebtSchedule.Paid> paid = debts.paid(line.account().id());
                linked |= !paid.isEmpty();
                debtItems.add(debtItem(line, days, today, paid));
                List<YearMonth> months = assumedMonths(line, days, today, paid);
                if (!months.isEmpty()) {
                    assumed.put(line.account().id(), months);
                }
            }
        }
        series.addAll(archivedSeries(today));
        return new Wealth(today, List.copyOf(lines), NetWorth.today(items), NetWorth.overTime(series), investmentTotal(lines, null),
                investmentsByScope(lines), investmentsOverTime(investmentSeries, allFlows, today), DebtTotal.of(debtItems), linked, Map.copyOf(assumed));
    }

    /**
     * The archived accounts that have an archive date (issue #328), each as the line it was: counted on the days before that date, so a past day
     * of the chart is the net worth of that day and not the one of the accounts in use now. An account archived before the date was stored has
     * none and stays out of the past, as it was. Today's figures never count them.
     */
    private List<NetWorth.Line> archivedSeries(LocalDate today) {
        Map<Long, LocalDate> archivedOn = accounts.archiveDates();
        List<NetWorth.Line> series = new ArrayList<>();
        for (AccountSummary summary : accounts.list(true)) {
            LocalDate until = archivedOn.get(summary.account().id());
            if (until == null) {
                continue;
            }
            List<BalanceSeries.DayValue> values = accounts.dailyHistory(summary.account().id()).stream()
                    .map(entry -> new BalanceSeries.DayValue(entry.date(), entry.amount().cents())).toList();
            series.add(new NetWorth.Line(summary.account().kind() == Kind.DEBT, BalanceSeries.of(values, today, freshness.limitDays(summary.account())),
                    until));
        }
        return series;
    }

    /** The counted accounts with their newest balance and standing, sorted by name. */
    private List<Line> countedLines() {
        List<Line> lines = new ArrayList<>();
        for (AccountSummary summary : accounts.list(false)) {
            Account account = summary.account();
            if (account.source() == Source.BOOKKEEPING) {
                continue; // it holds no balance
            }
            BalanceEntry latest = summary.latest().orElse(null);
            lines.add(new Line(account, latest == null ? null : latest.amount(), latest == null ? null : latest.date(),
                    freshness.standing(account, latest)));
        }
        lines.sort(Comparator.comparing((Line line) -> line.account().name().toLowerCase(Locale.ROOT)).thenComparingLong(line -> line.account().id()));
        return lines;
    }

    private static List<NetWorth.Item> items(List<Line> lines) {
        return lines.stream().map(line -> new NetWorth.Item(line.account().id(), line.account().name(),
                line.account().kind().code(), line.account().scope().code(), line.debt(),
                line.hasBalance() ? OptionalLong.of(line.balance().cents()) : OptionalLong.empty())).toList();
    }

    /**
     * The figures of one debt (issue #289): the same {@link DebtSchedule} calls with the same inputs as its account page, from every balance
     * entered, the terms and the payments the owner linked to transactions (issue #287), so the interest follows what was paid. The
     * payoff still runs from the newest balance on the terms. A debt without a balance or without terms gets no figure and says which is missing.
     */
    private DebtTotal.Item debtItem(Line line, List<BalanceEntry> days, LocalDate today, List<DebtSchedule.Paid> paid) {
        List<DebtTerms> terms = debts.terms(line.account().id());
        List<DebtSchedule.Terms> plainTerms = terms.stream()
                .map(t -> new DebtSchedule.Terms(t.appliesFrom(), t.rateThousandths(), t.payment().cents())).toList();
        if (days.isEmpty() || plainTerms.isEmpty()) {
            return new DebtTotal.Item(line.account().id(), line.account().name(), !days.isEmpty(), !plainTerms.isEmpty(), Optional.empty(), Optional.empty(), null);
        }
        List<DebtSchedule.Balance> balances = days.stream().map(e -> new DebtSchedule.Balance(e.date(), e.amount().cents())).toList();
        return new DebtTotal.Item(line.account().id(), line.account().name(), true, true,
                DebtSchedule.interestInYear(balances, plainTerms, today.getYear(), today, paid),
                DebtSchedule.interestInYear(balances, plainTerms, today.getYear() - 1, today, paid),
                DebtSchedule.project(balances.getLast(), plainTerms, today));
    }

    /** The months of this debt that took the payment of the terms for want of a linked one: what its account page names, from the same inputs. */
    private List<YearMonth> assumedMonths(Line line, List<BalanceEntry> days, LocalDate today, List<DebtSchedule.Paid> paid) {
        List<DebtSchedule.Terms> plainTerms = debts.terms(line.account().id()).stream()
                .map(t -> new DebtSchedule.Terms(t.appliesFrom(), t.rateThousandths(), t.payment().cents())).toList();
        if (paid.isEmpty() || days.isEmpty() || plainTerms.isEmpty()) {
            return List.of();
        }
        return DebtSchedule.assumedMonths(days.stream().map(e -> new DebtSchedule.Balance(e.date(), e.amount().cents())).toList(), plainTerms, paid, today);
    }

    private static InvestmentsOverTime investmentsOverTime(List<NetWorth.Line> series, List<InvestmentResult.Flow> flows, LocalDate today) {
        List<InvestmentResult.Flow> ordered = flows.stream().sorted(Comparator.comparing(InvestmentResult.Flow::day)).toList();
        return new InvestmentsOverTime(NetWorth.overTime(series), PutInSeries.of(ordered, today));
    }

    /** The same total for each scope that has an investment account (issue #332), private first. */
    private List<ScopeInvestments> investmentsByScope(List<Line> lines) {
        List<ScopeInvestments> result = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            if (lines.stream().anyMatch(line -> line.account().kind() == Kind.INVESTMENT && line.account().scope() == scope)) {
                result.add(new ScopeInvestments(scope, investmentTotal(lines, scope)));
            }
        }
        return List.copyOf(result);
    }

    /**
     * The total gain or loss (issue #281): each counted investment account's own {@link InvestmentResult}, added up by {@link InvestmentTotal};
     * of one scope only when {@code scope} is given (issue #332), else of all.
     */
    private InvestmentTotal.Outcome investmentTotal(List<Line> lines, Scope scope) {
        List<InvestmentTotal.Item> items = new ArrayList<>();
        for (Line line : lines) {
            if (line.account().kind() != Kind.INVESTMENT || (scope != null && line.account().scope() != scope)) {
                continue;
            }
            List<InvestmentResult.Flow> flows = investments.flows(line.account().id()).stream()
                    .map((InvestmentFlow flow) -> new InvestmentResult.Flow(flow.date(), flow.amount().cents())).toList();
            InvestmentResult result = InvestmentResult.of(flows, line.hasBalance() ? new InvestmentResult.Value(line.date(), line.balance().cents()) : null);
            items.add(new InvestmentTotal.Item(line.account().id(), line.account().name(), line.hasBalance(), result));
        }
        return InvestmentTotal.of(items);
    }
}
