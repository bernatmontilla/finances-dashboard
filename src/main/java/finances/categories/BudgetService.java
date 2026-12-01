package finances.categories;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.FixedCostBasis;
import finances.accounts.Scope;
import finances.accounts.TransactionService;
import finances.categories.BudgetException.Reason;
import finances.categories.BudgetHistory.Step;
import finances.money.Money;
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

    /** The largest limit (a thousand million euro): far above any budget, and small enough that no product of cents below can overflow. */
    public static final long MAX_LIMIT_CENTS = 100_000_000_000L;

    /**
     * One budgeted category in one month.
     *
     * @param category the category (archived ones keep the months they had)
     * @param progress what was spent against the limit that applied in the month
     */
    public record BudgetRow(Category category, BudgetProgress progress) {

        public long limitCents() {
            return progress.limitCents();
        }

        public long spentCents() {
            return progress.spentCents();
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
    private final int nearPercent;

    @Autowired
    public BudgetService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactionManager, AccountService accounts,
            TransactionService transactions, @Value("${finances.budgets.near-percent:" + DEFAULT_NEAR_PERCENT + "}") int nearPercent) {
        if (nearPercent < 1 || nearPercent > 100) {
            throw new IllegalArgumentException("finances.budgets.near-percent must be a whole number from 1 to 100.");
        }
        this.jdbc = jdbc;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactionManager);
        this.accounts = accounts;
        this.transactions = transactions;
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
            LocalDate today = today();
            for (Map.Entry<Long, Long> limit : limits.entrySet()) {
                rows.add(new BudgetRow(categories.get(limit.getKey()),
                        BudgetProgress.of(spent.getOrDefault(limit.getKey(), 0L), limit.getValue(), nearPercent, month, today)));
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
     * What was spent in a month, in cents, per category: minus the sum of the signed amounts, so a refund (money coming in on the
     * category) lowers it and a figure below zero is shown as it is. Counted are the booked rows of the private accounts (archived ones and
     * the account of the private-expenses source included) that are not transfers and that their source still reports, booked within the
     * month. A split row counts each part in its own category with the part's signed amount; any other row counts in the category the owner
     * chose, else the one a rule gave it, and a row without a category in none. One grouped query, every value bound.
     */
    Map<Long, Long> spent(YearMonth month) {
        Map<Long, Long> spent = new HashMap<>();
        String counted = " a.scope = 'private' and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null"
                + " and t.booking_date >= ? and t.booking_date <= ?";
        String sql = "select category_id, sum(cents) as cents from ("
                + " select p.category_id as category_id, p.amount_cents as cents from transaction_split_part p"
                + " join transactions t on t.id = p.transaction_id join account a on a.id = t.account_id where" + counted
                + " union all"
                + " select coalesce(h.category_id, t.rule_category_id) as category_id, t.amount_cents as cents from transactions t"
                + " join account a on a.id = t.account_id left join transaction_category h on h.transaction_id = t.id where" + counted
                + " and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)"
                + " and coalesce(h.category_id, t.rule_category_id) is not null"
                + ") group by category_id";
        String from = month.atDay(1).toString();
        String to = month.atEndOfMonth().toString();
        jdbc.sql(sql).params(from, to, from, to).query(rs -> {
            spent.put(rs.getLong("category_id"), Math.negateExact(rs.getLong("cents")));
        });
        return spent;
    }

    /**
     * What the spent figures rest on (hard rule 9): the private accounts in use and the account of the private-expenses source when it
     * exists, and the oldest of their latest deliveries; empty when there is no such account; the oldest is empty when one of them never
     * had a delivery. Whether one of them is stale is {@code FreshnessService}'s to say.
     */
    public Optional<FixedCostBasis> basis() {
        TreeSet<Long> involved = new TreeSet<>();
        accounts.list(false).stream().filter(s -> s.account().scope() == Scope.PRIVATE).forEach(s -> involved.add(s.account().id()));
        accounts.bookkeepingAccount().map(Account::id).ifPresent(involved::add);
        if (involved.isEmpty()) {
            return Optional.empty();
        }
        Map<Long, Instant> delivered = transactions.lastDelivered();
        Instant oldest = null;
        for (long accountId : involved) {
            Instant at = delivered.get(accountId);
            if (at == null) {
                return Optional.of(new FixedCostBasis(involved, Optional.empty()));
            }
            if (oldest == null || at.isBefore(oldest)) {
                oldest = at;
            }
        }
        return Optional.of(new FixedCostBasis(involved, Optional.ofNullable(oldest)));
    }

    // ----- writing

    /**
     * Gives a category a monthly limit from this month on, or changes it. Only a limit above zero, in euro and not above
     * {@link #MAX_LIMIT_CENTS}; only an active category of the private scope or both. Doing it twice in one month keeps one row holding
     * the last value; earlier months keep the limit they had. Refused with nothing stored when anything is wrong.
     */
    public synchronized void set(long categoryId, long limitCents, String currency) {
        if (!Money.EUR.equals(currency)) {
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
        YearMonth month = thisMonth();
        // The check above is repeated inside the statement, so a concurrent archive cannot be slipped past.
        Integer written = inTransaction.execute(status -> BudgetRows.putIfActive(jdbc, categoryId, month, limitCents, now));
        if (written == null || written == 0) {
            throw new BudgetException(Reason.ARCHIVED);
        }
        LOG.info("Saved a budget");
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
