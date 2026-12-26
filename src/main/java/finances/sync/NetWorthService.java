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
import finances.money.BuildUp;
import finances.money.DebtSchedule;
import finances.money.DebtTotal;
import finances.money.Freshness;
import finances.money.InvestmentResult;
import finances.money.InvestmentTotal;
import finances.money.Money;
import finances.money.NetWorth;
import finances.money.PutInSeries;
import finances.settings.BusinessInNetWorth;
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
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * The wealth page (issue #265, {@code docs/decisions/265-wealth-page.md}): gathers the facts and hands them to {@link NetWorth}, where the
 * rules are. It decides only <i>which</i> facts count: the newest balance of every active account (all four kinds; archived
 * accounts and the bookkeeping account never), and for the history each account's daily balances carried the way the account chart
 * carries them ({@link BalanceSeries}). The business counts as the owner chose ({@link BusinessInNetWorth},
 * {@code docs/decisions/business-in-net-worth.md}): with Business available instead of its current and savings accounts, so the same money
 * is never counted twice, with the balances of its accounts, or not at all. How old a figure is and why it is stale is what the sources already say (hard rule 9). Read only:
 * it stores nothing, asks nobody for anything, and logs nothing (hard rule 11).
 */
@Service
public class NetWorthService {

    private final AccountService accounts;
    private final FreshnessService freshness;
    private final InvestmentService investments;
    private final DebtService debts;
    private final HeadlineService headlines;
    private final BusinessAvailableHistory availableHistory;
    private final AfterTaxService afterTax;
    private final BusinessInNetWorth businessChoice;

    NetWorthService(AccountService accounts, FreshnessService freshness, InvestmentService investments, DebtService debts, HeadlineService headlines,
            BusinessAvailableHistory availableHistory, AfterTaxService afterTax, BusinessInNetWorth businessChoice) {
        this.accounts = accounts;
        this.freshness = freshness;
        this.investments = investments;
        this.debts = debts;
        this.headlines = headlines;
        this.availableHistory = availableHistory;
        this.afterTax = afterTax;
        this.businessChoice = businessChoice;
    }

    /**
     * One account in use with its newest balance ({@code balance} and {@code date} are null while it has none), why it is stale, and whether it
     * counts in net worth (an account of the business may not: {@link Business}).
     */
    public record Line(Account account, Money balance, LocalDate date, Optional<Freshness.Stale> stale, boolean counted) {

        public boolean hasBalance() {
            return balance != null;
        }

        public boolean debt() {
            return account.kind() == Kind.DEBT;
        }
    }

    /**
     * How the business counts. {@code how} is what applies: the owner's choice, except that {@code AVAILABLE} without an after-tax source is
     * {@code ACCOUNTS}, because there is no Business available then. {@code present} says there is a business at all (an account in use or a source).
     * {@code available} is the number that counts, only with {@code AVAILABLE}.
     */
    public record Business(BusinessInNetWorth.Choice how, boolean present, Optional<Available> available) {

        private boolean counts(Account account) {
            return account.scope() != Scope.BUSINESS || switch (how) {
                case ACCOUNTS -> true;
                case NONE -> false;
                case AVAILABLE -> account.kind() != Kind.CURRENT && account.kind() != Kind.SAVINGS;
            };
        }
    }

    /** Business available as the headline shows it, the day it is correct as of and why it is stale; {@code amount} and {@code date} are null while it is not known. */
    public record Available(Money amount, LocalDate date, Optional<Freshness.Stale> stale) {

        public boolean known() {
            return amount != null;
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
     * What the wealth page shows: the accounts in use, how the business counts, today's figures, the history, the total gain or loss of the investment accounts and
     * the debt figures ({@code debts} has no debt in it when there is no debt account). {@code debtsLinked} says a payment is linked to
     * some debt (issue #287): its interest figures follow the linked payments, and the page says so. {@code debtsAssumed} names, per debt account
     * that has any (issue #563), the months that took the monthly payment of the terms because no payment was linked, oldest first: the same
     * months its account page names. {@code availableSince} is the day the history starts to count Business available (its first known day); before it
     * the business counts there with the balances of its accounts, or not at all when it has none here ({@code balancesBefore} is false). Empty when
     * Business available does not count or has no day.
     */
    public record Wealth(LocalDate today, List<Line> lines, Business business, NetWorth.Today figures, NetWorth.History history, InvestmentTotal.Outcome investments,
            List<ScopeInvestments> investmentsByScope, InvestmentsOverTime investmentsOverTime, DebtTotal.Outcome debts, boolean debtsLinked,
            Map<Long, List<YearMonth>> debtsAssumed, Optional<LocalDate> availableSince,
            boolean balancesBefore) {

        /** The oldest date of what counts, empty when nothing counted has a figure. */
        public Optional<LocalDate> oldest() {
            return NetWorthService.oldest(lines, business);
        }

        /** Whether something that counts is stale. */
        public boolean anyStale() {
            return NetWorthService.anyStale(lines, business);
        }
    }

    /**
     * Today's net worth only (issue #307): what the overview shows, without the daily history and the debt schedules the wealth page also
     * loads. It counts the same lines and calls the same {@link NetWorth#today}, so the two figures cannot differ.
     */
    public record Glance(LocalDate today, List<Line> lines, Business business, NetWorth.Today figures) {

        /** The oldest date of what counts, empty when nothing counted has a figure. */
        public Optional<LocalDate> oldest() {
            return NetWorthService.oldest(lines, business);
        }

        /** Whether something that counts is stale. */
        public boolean anyStale() {
            return NetWorthService.anyStale(lines, business);
        }
    }

    public Glance today() {
        Business business = business();
        List<Line> lines = lines(business);
        return new Glance(accounts.today(), List.copyOf(lines), business, NetWorth.today(items(lines, business)));
    }

    public Wealth wealth() {
        LocalDate today = accounts.today();
        Business business = business();
        List<Line> lines = lines(business);
        List<NetWorth.Item> items = items(lines, business);
        List<NetWorth.Line> series = new ArrayList<>();
        List<NetWorth.Line> investmentSeries = new ArrayList<>();
        List<InvestmentResult.Flow> allFlows = new ArrayList<>();
        List<DebtTotal.Item> debtItems = new ArrayList<>();
        boolean linked = false;
        Map<Long, List<YearMonth>> assumed = new LinkedHashMap<>();
        List<BalanceSeries.DayValue> availableDays = availableDays(business, today);
        Optional<LocalDate> availableSince = availableDays.stream().findFirst().map(BalanceSeries.DayValue::day);
        List<NetWorth.Line> replaced = new ArrayList<>();
        boolean replacedKnown = true;
        for (Line line : lines) {
            List<BalanceEntry> days = accounts.dailyHistory(line.account().id());
            List<BalanceSeries.DayValue> values = days.stream().map(entry -> new BalanceSeries.DayValue(entry.date(), entry.amount().cents())).toList();
            NetWorth.Line netLine = new NetWorth.Line(line.debt(), BalanceSeries.of(values, today, freshness.limitDays(line.account())));
            if (line.counted()) {
                series.add(netLine);
            } else if (availableSince.isPresent()) {
                replaced.add(new NetWorth.Line(line.debt(), netLine.segments(), availableSince.get()));
                replacedKnown &= !days.isEmpty() && days.getFirst().date().isBefore(availableSince.get());
            }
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
        int archivedFrom = series.size();
        series.addAll(archivedSeries(today, business, availableSince));
        boolean balancesBefore = !replaced.isEmpty() || series.size() > archivedFrom;
        if (business.available().isPresent()) {
            // A replaced account in use without a balance before that day: the business was not known then, so the line starts there. Unknown is never zero.
            series.addAll(replacedKnown ? replaced : List.of());
            series.add(new NetWorth.Line(false, BalanceSeries.of(availableDays, today, afterTax.limitDays()),
                    replacedKnown ? availableSince.orElse(null) : null, null));
        }
        return new Wealth(today, List.copyOf(lines), business, NetWorth.today(items), NetWorth.overTime(series), investmentTotal(lines, null),
                investmentsByScope(lines), investmentsOverTime(investmentSeries, allFlows, today), DebtTotal.of(debtItems), linked, Map.copyOf(assumed),
                availableSince, balancesBefore);
    }

    /**
     * The archived accounts that have an archive date (issue #328), each as the line it was: counted on the days before that date, so a past day
     * of the chart is the net worth of that day and not the one of the accounts in use now. An account archived before the date was stored has
     * none and stays out of the past, as it was. Today's figures never count them. One whose money Business available stands for counts until
     * that has its first day at the latest, and one of a business that does not count never does, like the ones in use.
     */
    private List<NetWorth.Line> archivedSeries(LocalDate today, Business business, Optional<LocalDate> availableSince) {
        Map<Long, LocalDate> archivedOn = accounts.archiveDates();
        List<NetWorth.Line> series = new ArrayList<>();
        for (AccountSummary summary : accounts.list(true)) {
            LocalDate until = archivedOn.get(summary.account().id());
            if (until == null) {
                continue;
            }
            if (!business.counts(summary.account())) {
                if (availableSince.isEmpty()) {
                    continue;
                }
                until = until.isBefore(availableSince.get()) ? until : availableSince.get();
            }
            List<BalanceSeries.DayValue> values = accounts.dailyHistory(summary.account().id()).stream()
                    .map(entry -> new BalanceSeries.DayValue(entry.date(), entry.amount().cents())).toList();
            series.add(new NetWorth.Line(summary.account().kind() == Kind.DEBT, BalanceSeries.of(values, today, freshness.limitDays(summary.account())),
                    until));
        }
        return series;
    }

    /**
     * Business available per day for the history: the recorded days, with today's own figure for today, so the line ends at the figure
     * shown. A stale day is left out (a break). Empty when Business available does not count.
     */
    private List<BalanceSeries.DayValue> availableDays(Business business, LocalDate today) {
        if (business.available().isEmpty()) {
            return List.of();
        }
        List<BalanceSeries.DayValue> days = new ArrayList<>(DailyHistory.series(availableHistory.days()));
        Available now = business.available().get();
        if (now.known() && now.stale().isEmpty()) {
            days.removeIf(day -> !day.day().isBefore(today));
            days.add(new BalanceSeries.DayValue(today, now.amount().cents()));
        }
        return days;
    }

    private Business business() {
        boolean source = headlines.businessSourceConfigured();
        boolean present = source || accounts.list(false).stream().anyMatch(summary -> summary.account().scope() == Scope.BUSINESS);
        BusinessInNetWorth.Choice how = businessChoice.choice();
        if (how == BusinessInNetWorth.Choice.AVAILABLE && !source) {
            how = BusinessInNetWorth.Choice.ACCOUNTS;
        }
        return new Business(how, present, how == BusinessInNetWorth.Choice.AVAILABLE ? Optional.of(available()) : Optional.empty());
    }

    /** The headline number as it is: it is not calculated again here, and a hidden one is unknown, never zero. */
    private Available available() {
        BuildUp.Result result = headlines.business().result();
        if (!result.shown()) {
            return new Available(null, null, Optional.empty());
        }
        return new Available(result.total(), LocalDate.ofInstant(result.oldest().asOf(), accounts.zone()), result.stale().stream().map(BuildUp.Line::stale).findFirst());
    }

    /** The oldest date of what counts: the accounts and Business available; empty when nothing counted has a figure. */
    private static Optional<LocalDate> oldest(List<Line> lines, Business business) {
        return Stream.concat(lines.stream().filter(Line::counted).filter(Line::hasBalance).map(Line::date),
                business.available().filter(Available::known).map(Available::date).stream()).min(Comparator.naturalOrder());
    }

    private static boolean anyStale(List<Line> lines, Business business) {
        return lines.stream().anyMatch(line -> line.counted() && line.stale().isPresent()) || business.available().flatMap(Available::stale).isPresent();
    }

    /** The accounts in use with their newest balance and standing, and whether each counts, sorted by name. */
    private List<Line> lines(Business business) {
        List<Line> lines = new ArrayList<>();
        for (AccountSummary summary : accounts.list(false)) {
            Account account = summary.account();
            if (account.source() == Source.BOOKKEEPING) {
                continue; // it holds no balance
            }
            BalanceEntry latest = summary.latest().orElse(null);
            lines.add(new Line(account, latest == null ? null : latest.amount(), latest == null ? null : latest.date(),
                    freshness.standing(account, latest), business.counts(account)));
        }
        lines.sort(Comparator.comparing((Line line) -> line.account().name().toLowerCase(Locale.ROOT)).thenComparingLong(line -> line.account().id()));
        return lines;
    }

    private static List<NetWorth.Item> items(List<Line> lines, Business business) {
        List<NetWorth.Item> items = new ArrayList<>(lines.stream().filter(Line::counted).map(line -> new NetWorth.Item(line.account().id(), line.account().name(),
                line.account().kind().code(), line.account().scope().code(), line.debt(),
                line.hasBalance() ? OptionalLong.of(line.balance().cents()) : OptionalLong.empty())).toList());
        business.available().ifPresent(available -> items.add(new NetWorth.Item(0, NetWorth.AVAILABLE, NetWorth.AVAILABLE, Scope.BUSINESS.code(), false,
                available.known() ? OptionalLong.of(available.amount().cents()) : OptionalLong.empty())));
        return items;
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
