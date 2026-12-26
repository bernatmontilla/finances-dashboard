package finances.categories;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.FixedCostBasis;
import finances.accounts.FixedCostMonth;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeService;
import finances.accounts.Scope;
import finances.accounts.TransactionService;
import finances.categories.BudgetException.Reason;
import finances.categories.BudgetHistory.Step;
import finances.money.Money;
import finances.money.Regional;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Monthly budgets per private category (issue #119, docs/decisions/119-budgets.md). The only writer of the {@code budget} table (its SQL is
 * {@link BudgetRows}; {@link CategoryService#merge} calls that inside its own transaction). What was spent is never stored: {@link #month}
 * works it out from the booked transactions when read, so a sync, an import, a restore or a migration has nothing to write and nothing to
 * lose (hard rule 10). Setting, changing or removing always writes the row of the current month, so an earlier month never changes.
 * Nothing here logs a category name or an amount (hard rule 11); a refusal names its reason only.
 */
@Service
public class BudgetService {

    private static final Logger LOG = LoggerFactory.getLogger(BudgetService.class);

    /** The default of {@code finances.budgets.near-percent}. */
    public static final int DEFAULT_NEAR_PERCENT = 80;

    /** The largest limit (a thousand million): far above any budget, and small enough that no product of cents below can overflow. */
    public static final long MAX_LIMIT_CENTS = 100_000_000_000L;

    /** How many months after the current one a limit can be set for (issue #199): two years. */
    public static final int MAX_MONTHS_AHEAD = 24;

    /**
     * A limit the owner set for a month that has not begun (issue #199): from {@code from} on the limit is {@code limitCents}, or the budget ends
     * when it is null. It changes nothing until that month begins.
     */
    public record PlannedLimit(Category category, YearMonth from, Long limitCents) {

        public boolean isRemoval() {
            return limitCents == null;
        }
    }

    /** One category with a limit in a month, and the limit; what the forecast reads for months that have not begun (issue #199). */
    public record Limit(Category category, long limitCents) {
    }

    /**
     * One budgeted category in one month.
     *
     * @param category the category (archived ones keep the months they had)
     * @param progress what was spent and what is committed against the limit that applied in the month
     * @param committed the fixed costs behind {@code progress.committedCents()}, by name; empty for any month but the current one (issue #194)
     */
    public record BudgetRow(Category category, BudgetProgress progress, List<FixedCostMonth> committed) {

        public long limitCents() {
            return progress.limitCents();
        }

        public long spentCents() {
            return progress.spentCents();
        }

        public long committedCents() {
            return progress.committedCents();
        }

        /** The part of {@link #committedCents()} whose charge date has passed without a tick or a matching payment (issue #388). */
        public long overdueCommittedCents() {
            long overdue = 0;
            for (FixedCostMonth cost : committed) {
                if (cost.overdue()) {
                    overdue = Math.addExact(overdue, cost.amount().cents());
                }
            }
            return overdue;
        }

        /** The rest of {@link #committedCents()}: charged later this month or today (issue #388). */
        public long dueLaterCommittedCents() {
            return Math.subtractExact(committedCents(), overdueCommittedCents());
        }

        /** Near or over its limit: what the overview lists. */
        public boolean needsAttention() {
            return progress.near() || progress.over();
        }
    }

    /**
     * One month of the budgets page.
     *
     * @param rows the budgeted categories by name; empty for a month after the current one and for one before the first budget
     * @param available the categories that can get a budget now: active, private or both scopes, none yet; only for the current month
     * @param basis what the spent figures rest on (hard rule 9); empty when there is no private account
     */
    public record BudgetMonth(YearMonth month, YearMonth current, List<BudgetRow> rows, List<Category> available,
            Optional<FixedCostBasis> basis) {

        public boolean isCurrent() {
            return month.equals(current);
        }

        public boolean isFuture() {
            return month.isAfter(current);
        }

        /** The budgets of the month that are near or over their limit. */
        public List<BudgetRow> attention() {
            return rows.stream().filter(BudgetRow::needsAttention).toList();
        }
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    private final AccountService accounts;
    private final TransactionService transactions;
    private final SpendingService spending;
    private final FixedCostService fixedCosts;
    private final int nearPercent;

    /** The constructor the tests use: it builds the {@link SpendingService} the application gets injected. */
    public BudgetService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactionManager, AccountService accounts,
            TransactionService transactions, int nearPercent) {
        this(jdbc, clock, transactionManager, accounts, transactions, nearPercent,
                new SpendingService(jdbc, new IncomeService(jdbc, clock, accounts, transactions)));
    }

    @Autowired
    public BudgetService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactionManager, AccountService accounts,
            TransactionService transactions, @Value("${finances.budgets.near-percent:" + DEFAULT_NEAR_PERCENT + "}") int nearPercent,
            SpendingService spending) {
        if (nearPercent < 1 || nearPercent > 100) {
            throw new IllegalArgumentException("finances.budgets.near-percent must be a whole number from 1 to 100.");
        }
        this.jdbc = jdbc;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactionManager);
        this.accounts = accounts;
        this.transactions = transactions;
        this.spending = spending;
        this.fixedCosts = new FixedCostService(jdbc, clock, accounts, transactions);
        this.nearPercent = nearPercent;
    }

    public int nearPercent() {
        return nearPercent;
    }

    /** Today in the application's own time zone. */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    /** The calendar month of today in the application's own time zone. */
    public YearMonth thisMonth() {
        return YearMonth.from(today());
    }

    // ----- reading

    /** Every stored budget row, removals included, by category then month (the CSV export, issue #213). */
    public List<StoredBudget> storedBudgets() {
        return BudgetRows.all(jdbc);
    }

    /** The steps of a category's budget, oldest first: empty when it never had one. */
    public List<Step> steps(long categoryId) {
        return BudgetRows.steps(jdbc, categoryId);
    }

    /** The limit of a category in a month, in cents; empty when no budget applies. */
    public OptionalLong limitIn(long categoryId, YearMonth month) {
        return BudgetHistory.limitIn(steps(categoryId), month);
    }

    /**
     * The budgets of one month: for a month after the current one nothing (a limit cannot be set ahead), else every category whose limit
     * applies in it, with what was spent against that limit. Past months use the limit that applied then, current ones the day of the
     * month for the pace.
     */
    public BudgetMonth month(YearMonth month) {
        YearMonth current = thisMonth();
        if (month.isAfter(current)) {
            return new BudgetMonth(month, current, List.of(), List.of(), Optional.empty());
        }
        Map<Long, Category> categories = new LinkedHashMap<>();
        Map<Long, List<Step>> steps = new HashMap<>();
        jdbc.sql("select c.id, c.name, c.scope, c.archived, b.from_month, b.limit_cents"
                        + " from budget b join category c on c.id = b.category_id order by c.id, b.from_month")
                .query(rs -> {
                    long id = rs.getLong("id");
                    if (!categories.containsKey(id)) {
                        categories.put(id, category(rs));
                    }
                    Long limit = rs.getObject("limit_cents") == null ? null : rs.getLong("limit_cents");
                    steps.computeIfAbsent(id, key -> new ArrayList<>()).add(new Step(YearMonth.parse(rs.getString("from_month")), limit));
                });
        Map<Long, Long> limits = new HashMap<>();
        for (Map.Entry<Long, List<Step>> entry : steps.entrySet()) {
            BudgetHistory.limitIn(entry.getValue(), month).ifPresent(limit -> limits.put(entry.getKey(), limit));
        }
        List<BudgetRow> rows = new ArrayList<>();
        if (!limits.isEmpty()) {
            Map<Long, Long> spent = spent(month);
            // Issue #194: only the current month has fixed costs still to come; a past month is history and shows none.
            Map<Long, List<FixedCostMonth>> committed = month.equals(current) ? fixedCosts.committed() : Map.of();
            LocalDate today = today();
            for (Map.Entry<Long, Long> limit : limits.entrySet()) {
                List<FixedCostMonth> costs = committed.getOrDefault(limit.getKey(), List.of()).stream()
                        .sorted(Comparator.comparing((FixedCostMonth cost) -> cost.cost().name().toLowerCase(Locale.ROOT))
                                .thenComparingLong(cost -> cost.cost().id()))
                        .toList();
                long committedCents = 0;
                for (FixedCostMonth cost : costs) {
                    committedCents = Math.addExact(committedCents, cost.amount().cents());
                }
                rows.add(new BudgetRow(categories.get(limit.getKey()),
                        BudgetProgress.of(spent.getOrDefault(limit.getKey(), 0L), committedCents, limit.getValue(), nearPercent, month,
                                today),
                        costs));
            }
            rows.sort(Comparator.comparing((BudgetRow row) -> row.category().name().toLowerCase(Locale.ROOT)).thenComparingLong(
                    row -> row.category().id()));
        }
        List<Category> available = month.equals(current) ? available(limits.keySet()) : List.of();
        return new BudgetMonth(month, current, List.copyOf(rows), available, basis());
    }

    /** The categories that can get a budget: active, of the private scope or both, and not in {@code budgeted}; by name. */
    private List<Category> available(Set<Long> budgeted) {
        return jdbc.sql("select id, name, scope, archived from category where archived = 0 and (scope is null or scope = 'private')"
                        + " order by lower(name), id")
                .query((rs, row) -> category(rs))
                .list()
                .stream()
                .filter(category -> !budgeted.contains(category.id()))
                .toList();
    }

    /**
     * What was spent in a month, in cents, per category: {@link SpendingService}'s one calculation (issue #120), so this page and the
     * monthly review show the same figure. A row without a category is not budgeted and is left out here.
     */
    Map<Long, Long> spent(YearMonth month) {
        Map<Long, Long> spent = new HashMap<>(spending.spent(month));
        spent.remove(null);
        return spent;
    }

    /**
     * What the spent figures rest on (hard rule 9): the private accounts in use and the account of the private-expenses source when it
     * exists (and the account of a committed fixed cost, issue #194), and the oldest of their latest deliveries; empty when there is no such account; the oldest is empty when one of them never
     * had a delivery. Whether one of them is stale is {@code FreshnessService}'s to say.
     */
    public Optional<FixedCostBasis> basis() {
        TreeSet<Long> involved = new TreeSet<>();
        accounts.list(false).stream().filter(s -> s.account().scope() == Scope.PRIVATE).forEach(s -> involved.add(s.account().id()));
        accounts.bookkeepingAccount().map(Account::id).ifPresent(involved::add);
        // Issue #194: what is committed rests on the account a fixed cost leaves from, even when it was archived since.
        fixedCosts.committed().values().stream().flatMap(List::stream).map(month -> month.cost().accountId()).filter(java.util.Objects::nonNull)
                .forEach(involved::add);
        if (involved.isEmpty()) {
            return Optional.empty();
        }
        return FixedCostBasis.of(involved, transactions.accountsThatDeliver(), transactions.lastDelivered());
    }

    // ----- writing

    /**
     * Gives a category a monthly limit from this month on, or changes it. Only a limit above zero, in the installation's currency and not above
     * {@link #MAX_LIMIT_CENTS}; only an active category of the private scope or both. Doing it twice in one month keeps one row holding
     * the last value; earlier months keep the limit they had. Refused with nothing stored when anything is wrong.
     */
    public synchronized void set(long categoryId, long limitCents, String currency) {
        set(categoryId, limitCents, currency, thisMonth());
    }

    /**
     * The same from {@code from} on (issue #199): this month or a later one, at most {@link #MAX_MONTHS_AHEAD} months after this one. A month
     * before this one is refused, because an earlier month never changes. A limit for a month that has not begun changes nothing until then and
     * can be taken back with {@link #cancelPlanned}; setting the same month twice keeps the last value.
     */
    public synchronized void set(long categoryId, long limitCents, String currency, YearMonth from) {
        checkFrom(from);
        if (!Regional.currency().equals(currency)) {
            throw new BudgetException(Reason.NOT_EURO);
        }
        if (limitCents == 0) {
            throw new BudgetException(Reason.LIMIT_ZERO);
        }
        if (limitCents < 0) {
            throw new BudgetException(Reason.LIMIT_NEGATIVE);
        }
        if (limitCents > MAX_LIMIT_CENTS) {
            throw new BudgetException(Reason.LIMIT_TOO_LARGE);
        }
        Category category = category(categoryId);
        if (category.scope() == Scope.BUSINESS) {
            throw new BudgetException(Reason.BUSINESS_ONLY);
        }
        if (category.archived()) {
            throw new BudgetException(Reason.ARCHIVED);
        }
        String now = Instant.now(clock).toString();
        // The check above is repeated inside the statement, so a concurrent archive cannot be slipped past.
        Integer written = inTransaction.execute(status -> BudgetRows.putIfActive(jdbc, categoryId, from, limitCents, now));
        if (written == null || written == 0) {
            throw new BudgetException(Reason.ARCHIVED);
        }
        LOG.info("Saved a budget");
    }

    /** A limit that {@link #start} refused: the cause is the {@link BudgetException} of {@link #set}. */
    public static final class StartRefused extends RuntimeException {

        private final long categoryId;

        private StartRefused(long categoryId, BudgetException cause) {
            super(cause.getMessage(), cause);
            this.categoryId = categoryId;
        }

        public long categoryId() {
            return categoryId;
        }
    }

    /**
     * Gives several categories, by id, their first limit from this month on: all of them or, when one is refused, none. A category that has a limit this
     * month keeps it, so a page that was opened before that limit was set never overwrites it (hard rule 10).
     */
    public synchronized void start(Map<Long, Long> limits) {
        inTransaction.executeWithoutResult(status -> limits.forEach((categoryId, limitCents) -> {
            if (limitIn(categoryId, thisMonth()).isPresent()) {
                return;
            }
            try {
                set(categoryId, limitCents, Regional.currency());
            } catch (BudgetException e) {
                throw new StartRefused(categoryId, e);
            }
        }));
    }

    private void checkFrom(YearMonth from) {
        YearMonth current = thisMonth();
        if (from.isBefore(current)) {
            throw new BudgetException(Reason.MONTH_PAST);
        }
        if (from.isAfter(current.plusMonths(MAX_MONTHS_AHEAD))) {
            throw new BudgetException(Reason.MONTH_TOO_FAR);
        }
    }

    /** The limits set for months that have not begun, by month then category name (issue #199). */
    public List<PlannedLimit> planned() {
        YearMonth current = thisMonth();
        List<PlannedLimit> planned = new ArrayList<>();
        jdbc.sql("select c.id, c.name, c.scope, c.archived, b.from_month, b.limit_cents from budget b join category c on c.id = b.category_id"
                        + " where b.from_month > ? order by b.from_month, lower(c.name), c.id")
                .param(current.toString())
                .query(rs -> {
                    planned.add(new PlannedLimit(category(rs), YearMonth.parse(rs.getString("from_month")),
                            rs.getObject("limit_cents") == null ? null : rs.getLong("limit_cents")));
                });
        return List.copyOf(planned);
    }

    /**
     * Takes back what was planned for a month that has not begun (issue #199): deletes that one row, so the limit goes back to what applied
     * before it. A row of this month or an earlier one is never deleted (refused with {@link Reason#MONTH_PAST}); a month with no row is
     * refused with {@link Reason#NO_BUDGET}.
     */
    public synchronized void cancelPlanned(long categoryId, YearMonth from) {
        if (!from.isAfter(thisMonth())) {
            throw new BudgetException(Reason.MONTH_PAST);
        }
        category(categoryId);
        Integer deleted = inTransaction.execute(status -> BudgetRows.delete(jdbc, categoryId, from));
        if (deleted == null || deleted == 0) {
            throw new BudgetException(Reason.NO_BUDGET);
        }
        LOG.info("Took back a planned budget");
    }

    /**
     * Every category with a limit in {@code month}, by name, archived ones included as in {@link #month}; empty for a month before the first
     * budget. Without what was spent: for a month that has not begun (the forecast, issue #199).
     */
    public List<Limit> limitsIn(YearMonth month) {
        Map<Long, Category> categories = new LinkedHashMap<>();
        Map<Long, List<Step>> steps = new HashMap<>();
        jdbc.sql("select c.id, c.name, c.scope, c.archived, b.from_month, b.limit_cents"
                        + " from budget b join category c on c.id = b.category_id order by c.id, b.from_month")
                .query(rs -> {
                    long id = rs.getLong("id");
                    if (!categories.containsKey(id)) {
                        categories.put(id, category(rs));
                    }
                    Long limit = rs.getObject("limit_cents") == null ? null : rs.getLong("limit_cents");
                    steps.computeIfAbsent(id, key -> new ArrayList<>()).add(new Step(YearMonth.parse(rs.getString("from_month")), limit));
                });
        List<Limit> limits = new ArrayList<>();
        for (Map.Entry<Long, List<Step>> entry : steps.entrySet()) {
            BudgetHistory.limitIn(entry.getValue(), month).ifPresent(limit -> limits.add(new Limit(categories.get(entry.getKey()), limit)));
        }
        limits.sort(Comparator.comparing((Limit limit) -> limit.category().name().toLowerCase(Locale.ROOT)).thenComparingLong(limit -> limit.category().id()));
        return List.copyOf(limits);
    }

    /** Takes the budget away from this month on; earlier months keep theirs. Refused when no limit applies this month. */
    public synchronized void remove(long categoryId) {
        category(categoryId);
        if (limitIn(categoryId, thisMonth()).isEmpty()) {
            throw new BudgetException(Reason.NO_BUDGET);
        }
        write(categoryId, null);
        LOG.info("Removed a budget");
    }

    private void write(long categoryId, Long limitCents) {
        String now = Instant.now(clock).toString();
        YearMonth month = thisMonth();
        inTransaction.executeWithoutResult(status -> BudgetRows.put(jdbc, categoryId, month, limitCents, now));
    }

    private Category category(long id) {
        return jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(id)
                .query((rs, row) -> category(rs))
                .optional()
                .orElseThrow(() -> new BudgetException(Reason.NOT_FOUND));
    }

    /** A category from a row that has {@code id}, {@code name}, {@code scope} and {@code archived}. */
    private static Category category(java.sql.ResultSet rs) throws java.sql.SQLException {
        String scope = rs.getString("scope");
        return new Category(rs.getLong("id"), rs.getString("name"), scope == null ? null : Scope.parse(scope), rs.getInt("archived") == 1);
    }
}
