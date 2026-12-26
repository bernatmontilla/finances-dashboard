package finances.sync;

import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.FixedCostBasis;
import finances.accounts.FixedCostMonth;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeService;
import finances.accounts.Reservation;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.SpendingService;
import finances.money.AmountFormatException;
import finances.money.BuildUp;
import finances.money.Forecast;
import finances.money.MonthlyReview;
import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The forecast of the private balance (issue #122): gathers what is known to come in and go out and hands it to {@link Forecast}, where
 * the day-by-day rules are. It decides only <i>which</i> facts count and on which day, and always from the same sources as the pages that
 * show them: the start balance is the counted lines of <i>Private free to spend</i> ({@link HeadlineService}), fixed costs come from
 * {@link FixedCostService#chargesToCome} and so from {@code ChargeSchedule}, income from {@link IncomeService}, reservations from
 * {@link ReservationService}, everyday spending from {@link BudgetService} and, for a category without a budget, from its average in
 * {@link SpendingService} (issue #207). How old the figure is, and why it is stale, is what those
 * sources already say (hard rule 9): no new rule. Read only: it stores nothing, asks nobody for anything, and logs nothing.
 *
 * <p>The threshold is the one the owner set in Settings (issue #210, {@code NotificationService.saveForecastWarnBelow}, read each time because
 * a restore swaps the database file), else {@code finances.forecast.warn-below-euros}: a whole number of euros from 0 to 1,000,000; any other
 * value of the property stops the application at start with a message that names it.
 */
@Service
public class ForecastService {

    /** The default of {@code finances.forecast.warn-below-euros}. */
    public static final long DEFAULT_WARN_BELOW_EUROS = 0;

    /** The largest threshold, in whole units of the currency (the property is older than the choice of a currency, hence its name). */
    public static final long MAX_WARN_BELOW_EUROS = 1_000_000;

    /** How many months after this one the forecast goes on. */
    static final int MONTHS_AHEAD = 3;

    /** The days between two points of the weekly part. */
    static final int STEP_DAYS = 7;

    private final HeadlineService headlines;
    private final AccountService accounts;
    private final FixedCostService fixedCosts;
    private final IncomeService income;
    private final ReservationService reservations;
    private final Bills bills;
    private final BudgetService budgets;
    private final SpendingService spending;
    private final MonthlyReviewService reviews;
    private final JdbcClient jdbc;
    private final long warnBelowEuros;

    ForecastService(HeadlineService headlines, AccountService accounts, FixedCostService fixedCosts, IncomeService income,
            ReservationService reservations, BudgetService budgets, SpendingService spending, MonthlyReviewService reviews,
            JdbcClient jdbc, @Value("${finances.forecast.warn-below-euros:" + DEFAULT_WARN_BELOW_EUROS + "}") String warnBelowEuros) {
        this.headlines = headlines;
        this.accounts = accounts;
        this.fixedCosts = fixedCosts;
        this.income = income;
        this.reservations = reservations;
        this.bills = new Bills(fixedCosts, reservations);
        this.budgets = budgets;
        this.spending = spending;
        this.reviews = reviews;
        this.jdbc = jdbc;
        this.warnBelowEuros = parseThreshold(warnBelowEuros);
    }

    private static long parseThreshold(String text) {
        String message = "finances.forecast.warn-below-euros must be a whole number of euros from 0 to " + MAX_WARN_BELOW_EUROS + ".";
        long value;
        try {
            value = Long.parseLong(text.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(message);
        }
        if (value < 0 || value > MAX_WARN_BELOW_EUROS) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }

    /**
     * The forecast, or why there is none. {@code number} is <i>Private free to spend</i>, whose counted lines the start balance was taken
     * from (they carry the age and the stale reason of every account); {@code basis} is what the spending and the dates rest on, as on
     * the budgets page. {@code result} is null when the forecast is hidden ({@code hidden} says why, {@code hiddenLabels} names the accounts
     * without a balance). {@code averageMonths} is how many full months the average of a category without a budget rests on (0 to 12;
     * 0: there is no full month of history yet and that spending is not included).
     */
    public record Estimate(LocalDate today, Money start, Forecast.Result result, BuildUp.Hidden hidden, List<String> hiddenLabels,
            HeadlineService.PrivateNumber number, Optional<FixedCostBasis> basis, int averageMonths, List<BudgetTake> budgetTakes,
            Notes notes) {

        public Estimate {
            budgetTakes = List.copyOf(budgetTakes);
        }

        /** An estimate that takes nothing out of a budget (the forecast is hidden, or no fixed cost is in a budget's category). */
        public Estimate(LocalDate today, Money start, Forecast.Result result, BuildUp.Hidden hidden, List<String> hiddenLabels,
                HeadlineService.PrivateNumber number, Optional<FixedCostBasis> basis, int averageMonths) {
            this(today, start, result, hidden, hiddenLabels, number, basis, averageMonths, List.of(), Notes.NONE);
        }

        /** Whether there is a forecast to show (it is hidden when the start balance is unknown or a sum does not fit). */
        public boolean shown() {
            return result != null && result.shown();
        }

        /** Why there is none: the reason of the start balance, or that a sum does not fit. */
        public BuildUp.Hidden reason() {
            return hidden != null ? hidden : BuildUp.Hidden.TOO_LARGE;
        }

        /** Whether the forecast rests on a stale part: a start account or the transactions it reads. */
        public boolean startStale() {
            return number.result().isStale();
        }
    }

    /**
     * What a budget leaves for everyday spending in a month once the fixed costs of its category are taken out (issue #383): {@code left}
     * is what the forecast spreads over the days (this month: what is left of the limit after what was spent, never below zero; a later
     * month: the limit), {@code fixedCosts} is the sum of the counted charges of that category that fall in the month. Only a budget with a
     * charge in the month has one.
     */
    public record BudgetTake(String category, YearMonth month, Money left, Money fixedCosts) {
    }

    /**
     * What the page says about what the forecast rests on, beyond the lines: {@code leftOutTransfers} are the names of the fixed costs that
     * only move money between counted accounts and so are left out (issue #481), {@code averages} the average per month of each category
     * without a budget that the forecast spends (issue #506), {@code gaps} why the months behind those averages may be incomplete (issue
     * #505, as the runway says it). All empty when there is nothing to say.
     */
    public record Notes(List<String> leftOutTransfers, List<AverageUsed> averages, List<MonthlyReview.Gap> gaps) {

        static final Notes NONE = new Notes(List.of(), List.of(), List.of());

        public Notes {
            leftOutTransfers = List.copyOf(leftOutTransfers);
            averages = List.copyOf(averages);
            gaps = List.copyOf(gaps);
        }
    }

    /** The average the forecast uses for a category without a budget: {@code category} is empty for spending without a category. */
    public record AverageUsed(String category, Money average) {
    }

    /** The threshold below which the overview warns, in cents (zero: only below zero): the owner's, else the configured one. */
    public Money warnBelow() {
        return stored().orElseGet(this::configured);
    }

    /** The threshold the owner set in Settings, empty when there is none (issue #210). */
    public Optional<Money> stored() {
        return jdbc.sql("select forecast_warn_below_cents from notification_settings where id = 1").query((rs, row) -> {
            long cents = rs.getLong(1);
            return rs.wasNull() ? Optional.<Money>empty() : Optional.of(Money.ofCents(cents));
        }).optional().orElse(Optional.empty());
    }

    /** The threshold of the configuration property, which applies while the owner has set none. */
    public Money configured() {
        return Money.ofCents(Math.multiplyExact(warnBelowEuros, 100L));
    }

    /** Whether the lowest expected balance is below zero or strictly below the threshold. A hidden forecast never warns. */
    public boolean warns(Estimate estimate) {
        if (!estimate.shown()) {
            return false;
        }
        long lowest = estimate.result().lowest().amount().cents();
        return lowest < 0 || lowest < warnBelow().cents();
    }

    public Estimate estimate() {
        return estimate(headlines.headlines());
    }

    /** The same for headlines the caller has already read. */
    public Estimate estimate(HeadlineService.Headlines both) {
        HeadlineService.PrivateNumber number = both.privateNumber();
        BuildUp.Result startNumber = number.result();
        LocalDate today = accounts.today();
        Optional<FixedCostBasis> basis = budgets.basis();
        YearMonth thisMonth = YearMonth.from(today);
        int averageMonths = MonthlyReview.averageMonths(thisMonth, reviews.historyStart());
        if (!startNumber.shown()) {
            return new Estimate(today, null, null, startNumber.hidden(), startNumber.hiddenLabels(), number, basis, averageMonths);
        }
        try {
            long startCents = 0;
            for (BuildUp.Line line : startNumber.lines()) {
                startCents = Math.addExact(startCents, line.amount().cents());
            }
            Money start = Money.ofCents(startCents);
            LocalDate horizon = thisMonth.plusMonths(MONTHS_AHEAD).atEndOfMonth();
            Set<Long> countedIds = new HashSet<>();
            number.counted().stream().map(AccountSummary::account).forEach(a -> countedIds.add(a.id()));
            List<Forecast.Event> events = new ArrayList<>();
            incomeEvents(events, today, thisMonth);
            Map<Long, String> leftOut = new java.util.TreeMap<>();
            List<FixedCostMonth> counted = fixedCostEvents(events, today, horizon, countedIds, leftOut);
            reservationEvents(events, today, horizon);
            Map<YearMonth, List<BudgetService.Limit>> limits = new HashMap<>();
            for (int i = 1; i <= MONTHS_AHEAD; i++) {
                limits.put(thisMonth.plusMonths(i), budgets.limitsIn(thisMonth.plusMonths(i)));
            }
            List<BudgetTake> takes = budgetEvents(events, today, thisMonth, counted, limits);
            List<AverageUsed> averages = averageEvents(events, today, thisMonth, averageMonths, countedIds, limits);
            Forecast.Result result = Forecast.of(today, start, events, periodEnds(today), holds());
            if (!result.shown()) {
                return new Estimate(today, null, null, BuildUp.Hidden.TOO_LARGE, List.of(), number, basis, averageMonths);
            }
            List<String> leftOutNames = leftOut.values().stream().distinct()
                    .sorted(Comparator.comparing((String name) -> name.toLowerCase(java.util.Locale.ROOT)).thenComparing(Comparator.naturalOrder())).toList();
            List<MonthlyReview.Gap> gaps = averageMonths == 0 || averages.isEmpty() ? List.of() : reviews.averageGaps(thisMonth, averageMonths, basis);
            return new Estimate(today, start, result, null, List.of(), number, basis, averageMonths, takes,
                    new Notes(leftOutNames, averages, gaps));
        } catch (ArithmeticException | AmountFormatException e) {
            return new Estimate(today, null, null, BuildUp.Hidden.TOO_LARGE, List.of(), number, basis, averageMonths);
        }
    }

    /**
     * The last days of the periods: today plus 7, 14 and so on while before the end of this month, then the end of this month (today
     * itself when that is today), then the end of each of the next three months.
     */
    static List<LocalDate> periodEnds(LocalDate today) {
        YearMonth thisMonth = YearMonth.from(today);
        LocalDate endOfMonth = thisMonth.atEndOfMonth();
        List<LocalDate> ends = new ArrayList<>();
        for (LocalDate day = today.plusDays(STEP_DAYS); day.isBefore(endOfMonth); day = day.plusDays(STEP_DAYS)) {
            ends.add(day);
        }
        ends.add(endOfMonth);
        for (int i = 1; i <= MONTHS_AHEAD; i++) {
            ends.add(thisMonth.plusMonths(i).atEndOfMonth());
        }
        return ends;
    }

    /**
     * Income of this month and the next three: what is expected and not yet received. A repeating source counts on its own date, an
     * irregular one on the last day of the month, and a date that has passed counts today. Income that no source claims counts for nothing.
     */
    private void incomeEvents(List<Forecast.Event> events, LocalDate today, YearMonth thisMonth) {
        for (int i = 0; i <= MONTHS_AHEAD; i++) {
            YearMonth month = thisMonth.plusMonths(i);
            for (IncomeMonth.SourceMonth row : income.month(month).sources()) {
                if (row.expected().isEmpty()) {
                    continue;
                }
                long open = Math.subtractExact(row.expected().get().cents(), row.received().cents());
                if (open <= 0) {
                    continue;
                }
                LocalDate due = row.source().isRepeating() ? row.source().schedule().chargeIn(month).orElse(month.atEndOfMonth())
                        : month.atEndOfMonth();
                boolean late = due.isBefore(today);
                events.add(new Forecast.Event(late ? today : due, Forecast.Kind.INCOME, row.source().name(), Money.ofCents(open), late));
            }
        }
    }

    /**
     * Private fixed costs still to come; one that leaves from an account that is not counted (savings, investment, debt, archived) is left
     * out, and so is one that only moves money to another counted account (issue #453): the counted total does not change. A transfer to
     * an own account that is not counted still leaves in full. A fixed cost of an active account that is not counted, paid to a counted
     * account, is money coming into the counted total: it is a {@code TRANSFER_IN} event of its full amount on its day (issue #480; none once its date has passed, because it may be in the start balance already), and takes
     * nothing out of a budget. Returns the charges that became a {@code FIXED_COST} event, so that {@link #budgetEvents} takes out of a
     * budget only what is counted here. {@code leftOut} gets the id and name of each fixed cost that only moves money between counted
     * accounts and has a charge to come, so that the page can say it was left out (issue #481).
     */
    private List<FixedCostMonth> fixedCostEvents(List<Forecast.Event> events, LocalDate today, LocalDate horizon, Set<Long> counted,
            Map<Long, String> leftOut) {
        List<FixedCostMonth> kept = new ArrayList<>();
        Set<Long> withinCounted = fixedCosts.transfersWithin(counted);
        Set<Long> active = new HashSet<>();
        accounts.list(false).forEach(s -> active.add(s.account().id()));
        for (FixedCostMonth charge : fixedCosts.chargesToCome(Scope.PRIVATE, today, horizon)) {
            Long account = charge.cost().accountId();
            boolean fromUncounted = account != null && !counted.contains(account);
            boolean comesIn = withinCounted.contains(charge.cost().id()) && fromUncounted && active.contains(account);
            if (!comesIn && (fromUncounted || withinCounted.contains(charge.cost().id()))) {
                if (!fromUncounted) {
                    leftOut.put(charge.cost().id(), charge.cost().name());
                }
                continue;
            }
            LocalDate due = charge.expected().orElseThrow();
            boolean late = due.isBefore(today);
            if (comesIn) {
                // An overdue one adds nothing: the payment is judged from the uncounted account's rows only, so it may have arrived already
                // and be in the start balance (or be unseen, or late); adding it would count money twice and make the figure too high.
                if (!late) {
                    events.add(new Forecast.Event(due, Forecast.Kind.TRANSFER_IN, charge.cost().name(), charge.amount(), false));
                }
                continue;
            }
            events.add(new Forecast.Event(late ? today : due, Forecast.Kind.FIXED_COST, charge.cost().name(),
                    charge.amount().negate(), late));
            kept.add(charge);
        }
        return kept;
    }

    /**
     * What the open private reservations hold back from the balance until they are due (issue #209), from the same open list the headline
     * number reads, so that on the first day the free-to-spend figure of the forecast is the headline's.
     */
    private List<Forecast.Hold> holds() {
        List<Forecast.Hold> holds = new ArrayList<>();
        for (Reservation reservation : reservations.open(Scope.PRIVATE)) {
            holds.add(new Forecast.Hold(reservation.amount(), reservation.dueDate(), reservation.anchorDate(), reservation.anchorAmount()));
        }
        return holds;
    }

    /** An open private reservation leaves the balance in full on its due date (today when that has passed): the forecast is of balances. */
    private void reservationEvents(List<Forecast.Event> events, LocalDate today, LocalDate horizon) {
        for (Reservation reservation : reservations.open(Scope.PRIVATE)) {
            boolean late = reservation.dueDate().isBefore(today);
            LocalDate day = late ? today : reservation.dueDate();
            if (!day.isAfter(horizon)) {
                events.add(new Forecast.Event(day, Forecast.Kind.RESERVATION, reservation.name(), reservation.amount().negate(), late));
            }
        }
    }

    /**
     * Everyday spending from the budgets: what is left of each limit this month is spread over the days from today, and in every later month
     * the limit that applies <i>in that month</i> is spread over it (issue #199: a limit can be set for a month ahead, so a later month has
     * the limit planned for it, or none when the budget ends then; an archived category's planned limit is not offered any more and counts
     * for nothing). A fixed cost of the budget's own category that the forecast counts as an event ({@code counted}) is taken out of the
     * budget's spread of the month it falls in, so the money leaves once (issue #208): the event itself keeps its full amount, and the
     * spread never goes below zero.
     */
    private List<BudgetTake> budgetEvents(List<Forecast.Event> events, LocalDate today, YearMonth thisMonth, List<FixedCostMonth> allCounted,
            Map<YearMonth, List<BudgetService.Limit>> limits) {
        List<BudgetTake> takes = new ArrayList<>();
        // A transfer between own accounts is not spending (issue #422): its event stays, but it takes nothing out of a budget's spread.
        Set<Long> transfers = fixedCosts.transferCosts();
        List<FixedCostMonth> counted = allCounted.stream().filter(charge -> !transfers.contains(charge.cost().id())).toList();
        for (BudgetService.BudgetRow row : budgets.month(thisMonth).rows()) {
            long id = row.category().id();
            long thisCharges = chargesOf(counted, id, today, thisMonth);
            long left = Math.max(0, Math.subtractExact(Math.subtractExact(row.limitCents(), row.spentCents()), thisCharges));
            spread(events, Forecast.Kind.BUDGET, row.category().name(), Money.ofCents(left), today, thisMonth.atEndOfMonth());
            take(takes, row.category().name(), thisMonth, left, thisCharges);
        }
        for (int i = 1; i <= MONTHS_AHEAD; i++) {
            YearMonth month = thisMonth.plusMonths(i);
            for (BudgetService.Limit limit : limits.get(month)) {
                if (limit.category().archived()) {
                    continue;
                }
                long charges = chargesOf(counted, limit.category().id(), today, month);
                long rest = Math.max(0, Math.subtractExact(limit.limitCents(), charges));
                spread(events, Forecast.Kind.BUDGET, limit.category().name(), Money.ofCents(rest), month.atDay(1), month.atEndOfMonth());
                take(takes, limit.category().name(), month, rest, charges);
            }
        }
        takes.sort(Comparator.comparing(BudgetTake::month).thenComparing(t -> t.category().toLowerCase(java.util.Locale.ROOT)));
        return takes;
    }

    /**
     * Everyday spending of the categories without a budget (issue #207), and of spending without a category: each one's average over the
     * last {@code months} full months ({@link MonthlyReview#averageMonths}, the n of the monthly review and the runway), without transfers
     * and without a row matched to a fixed cost or a reservation, because those already leave as events of their own. What is left of the average
     * this month is spread over the days from today, the whole average over every later month, as a budget's limit is. A category stands
     * for itself in a month in which it has no budget (issue #199): one with a budget this month and none in a later month (a planned
     * removal) is averaged from that month on, and one with a budget planned for a later month is averaged until then. With no full
     * month of history there is nothing to average. A refund larger than the spending gives an average below zero, which counts as nothing.
     * Only the accounts the start balance rests on count ({@code countedIds}): what the business pays (the bookkeeping account) or a
     * savings or loan account does not leave the private balance.
     */
    private List<AverageUsed> averageEvents(List<Forecast.Event> events, LocalDate today, YearMonth thisMonth, int months, Set<Long> countedIds,
            Map<YearMonth, List<BudgetService.Limit>> limits) {
        List<AverageUsed> used = new ArrayList<>();
        if (months == 0) {
            return used;
        }
        // A payment that was matched, and one that only arrived in the window of a charge without a match (issue #504), is the fixed cost's.
        // So is the bill a reservation was closed against the reservation's: its next round, if any, is an event as well.
        Set<Long> eventPayments = bills.between(thisMonth.minusMonths(months), thisMonth);
        SpendingService.Spending spent = spending.spending(thisMonth.minusMonths(months), thisMonth, eventPayments, countedIds);
        // The key null is spending without a category; its label is empty, which no category name is (the page says "No category").
        Map<Long, String> labels = new HashMap<>();
        Set<Long> budgetedNow = new HashSet<>();
        BudgetService.BudgetMonth now = budgets.month(thisMonth);
        for (Category category : now.available()) {
            labels.put(category.id(), category.name());
        }
        for (BudgetService.BudgetRow row : now.rows()) {
            budgetedNow.add(row.category().id());
            if (!row.category().archived()) {
                labels.put(row.category().id(), row.category().name());
            }
        }
        labels.put(null, "");
        for (Map.Entry<Long, String> entry : labels.entrySet()) {
            long sum = 0;
            for (int back = 1; back <= months; back++) {
                sum = Math.addExact(sum, spentIn(spent, thisMonth.minusMonths(back), entry.getKey()));
            }
            long average = MonthlyReview.average(sum, months);
            if (average <= 0) {
                continue;
            }
            boolean spends = !budgetedNow.contains(entry.getKey());
            if (spends) {
                long left = Math.max(0, Math.subtractExact(average, spentIn(spent, thisMonth, entry.getKey())));
                spread(events, Forecast.Kind.AVERAGE, entry.getValue(), Money.ofCents(left), today, thisMonth.atEndOfMonth());
            }
            for (int i = 1; i <= MONTHS_AHEAD; i++) {
                YearMonth month = thisMonth.plusMonths(i);
                if (entry.getKey() != null && limits.get(month).stream().anyMatch(l -> l.category().id() == entry.getKey())) {
                    continue; // a budget stands in for it in that month
                }
                spread(events, Forecast.Kind.AVERAGE, entry.getValue(), Money.ofCents(average), month.atDay(1), month.atEndOfMonth());
                spends = true;
            }
            if (spends) {
                used.add(new AverageUsed(entry.getValue(), Money.ofCents(average)));
            }
        }
        used.sort(Comparator.comparing((AverageUsed u) -> u.category().isEmpty()).thenComparing(u -> u.category().toLowerCase(java.util.Locale.ROOT)));
        return used;
    }

    /** What was spent in a month in a category ({@code null}: none); an empty month is an immutable map that refuses a null key. */
    private static long spentIn(SpendingService.Spending spent, YearMonth month, Long category) {
        Map<Long, Long> inMonth = spent.spent(month);
        return inMonth.isEmpty() ? 0L : inMonth.getOrDefault(category, 0L);
    }

    /** The sum of the counted charges of one category whose event falls in {@code month} (a late charge falls on today). */
    private static long chargesOf(List<FixedCostMonth> counted, long categoryId, LocalDate today, YearMonth month) {
        long sum = 0;
        for (FixedCostMonth charge : counted) {
            Long category = charge.cost().categoryId();
            LocalDate due = charge.expected().orElseThrow();
            if (category != null && category == categoryId && YearMonth.from(due.isBefore(today) ? today : due).equals(month)) {
                sum = Math.addExact(sum, charge.amount().cents());
            }
        }
        return sum;
    }

    private static void take(List<BudgetTake> takes, String category, YearMonth month, long left, long charges) {
        if (charges > 0) {
            takes.add(new BudgetTake(category, month, Money.ofCents(left), Money.ofCents(charges)));
        }
    }

    private static void spread(List<Forecast.Event> events, Forecast.Kind kind, String label, Money total, LocalDate from, LocalDate to) {
        List<Money> parts = Forecast.spreadDaily(total, from, to);
        for (int i = 0; i < parts.size(); i++) {
            if (!parts.get(i).isZero()) {
                events.add(new Forecast.Event(from.plusDays(i), kind, label, parts.get(i).negate(), false));
            }
        }
    }
}
