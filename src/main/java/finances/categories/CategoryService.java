package finances.categories;

import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.TransferService;
import finances.accounts.Scope;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.money.Money;
import finances.settings.AutomationSettings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The one place the categories, the rules and a category set by hand are written (issue #88,
 * docs/decisions/88-categories-and-rules.md), and the only writer of the {@code rule_*} columns of {@code transactions}. A delivery never
 * writes any of it (hard rule 10). One exception, to the check flag only: when a field the rules read changes (a delivery that changes the clean counterparty,
 * description, IBAN or direction of a row, a new derivation of the clean text, a completed cut-off name; #113, #143), the delivery or
 * {@code CleaningService} sets {@code rules_checked = 0} on a row that has no "no category" mark (also one with a hand choice or a split, #271), so that
 * {@link #categoriseNew} looks at it again; it never writes a category, a rule id or anything the owner entered. A rule changes the transactions it set only through {@link #apply}, after {@link #preview}; new
 * transactions are looked at once by {@link #categoriseNew}. Reads of a batch happen outside a write transaction and each batch is written
 * in its own short one, so a small machine never holds a long writer; the writes of {@link #categoriseNew}, {@link #apply}, {@link #removeHand} and {@link #rememberRule}
 * are bound to the values they read, so a row a delivery changed in between stays unchecked (issues #273, #344). Methods that write rules or run a pass share one lock, so a pass sees
 * one set of rules. A payment to a familiar payee that no rule matches is filed automatically ({@link #fileFamiliar}): it has a category in
 * {@code rule_category_id} and no {@code rule_id}. Nothing here logs a rule's text, an IBAN, a category name or an amount (hard rule 11).
 */
@Service
public class CategoryService {

    private static final Logger LOG = LoggerFactory.getLogger(CategoryService.class);

    /** Rows read and written at a time. */
    static final int BATCH_SIZE = 500;
    public static final int MAX_NAME_LENGTH = 60;
    public static final int MAX_TEXT_LENGTH = 100;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    private final CleaningService cleaning;
    private final TransferService transfers;
    private final int batchSize;
    private final AutomationSettings settings;

    @Autowired
    public CategoryService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions, CleaningService cleaning,
            TransferService transfers) {
        this(jdbc, clock, transactions, cleaning, transfers, BATCH_SIZE);
    }

    CategoryService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions, CleaningService cleaning, TransferService transfers,
            int batchSize) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactions);
        this.cleaning = cleaning;
        this.transfers = transfers;
        this.batchSize = batchSize;
        this.settings = new AutomationSettings(jdbc, clock);
    }

    // ----- categories

    /** Every category, the ones in use first and archived ones last, by name. */
    public List<Category> categories() {
        return jdbc.sql("select id, name, scope, archived from category order by archived, lower(name), id")
                .query(CategoryService::category)
                .list();
    }

    /** The categories that can be chosen: not archived. */
    public List<Category> active() {
        return categories().stream().filter(c -> !c.archived()).toList();
    }

    public Category category(long id) {
        return jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(id)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "category"));
    }

    /**
     * What stands on a category.
     *
     * @param rules rules that set it
     * @param byHand transactions where the owner chose it
     * @param byRule transactions a rule gave it
     * @param bySplit parts of a split (issue #99) that have it, and advances written off into it (issue #517)
     * @param fixedCosts fixed costs (issue #194) the owner gave it
     */
    public record Usage(long rules, long byHand, long byRule, long bySplit, long fixedCosts) {

        public boolean unused() {
            return rules == 0 && byHand == 0 && byRule == 0 && bySplit == 0 && fixedCosts == 0;
        }

        /** Everything that stands on the category. */
        public long total() {
            return rules + byHand + byRule + bySplit + fixedCosts;
        }
    }

    /**
     * A rule result that shows (issues #351, #271): the row is not a transfer between own accounts (it shows no category, #96) and has neither a
     * hand choice nor a split on top of it ("no category" marks keep the rule columns empty). Rule columns that sit under one of those are hidden,
     * so usage, a rule's set-by count and the category delete guard leave them out. On the alias {@code t}.
     */
    private static final String RULE_RESULT_SHOWS = "t.is_transfer = 0 and not exists (select 1 from transaction_category h where h.transaction_id = t.id)"
            + " and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)"
            + " and not exists (select 1 from transaction_no_category m where m.transaction_id = t.id)";

    public Usage usage(long id) {
        return jdbc.sql("select (select count(*) from category_rule where category_id = :id) as rules,"
                        + " (select count(*) from transaction_category where category_id = :id) as hand,"
                        + " (select count(*) from transactions t where t.rule_category_id = :id and " + RULE_RESULT_SHOWS + ") as byrule,"
                        + " (select count(*) from transaction_split_part where category_id = :id)"
                        + " + (select count(*) from advance_writeoff where category_id = :id) as bysplit,"
                        + " (select count(*) from fixed_cost where category_id = :id) as fixedcosts")
                .param("id", id)
                .query((rs, row) -> new Usage(rs.getLong("rules"), rs.getLong("hand"), rs.getLong("byrule"), rs.getLong("bysplit"),
                        rs.getLong("fixedcosts")))
                .single();
    }

    /**
     * How many transactions stand on each category as the owner sees them (issue #403): a hand choice, a rule result under neither a hand choice,
     * a "no category" mark nor a split, and a split once for each category among its parts. A category without any is not in the map. Read only.
     */
    public Map<Long, Long> rowsPerCategory() {
        Map<Long, Long> rows = new HashMap<>();
        jdbc.sql("""
                        select category_id, count(*) as n from (
                            select h.category_id from transaction_category h join transactions ht on ht.id = h.transaction_id
                              where ht.is_transfer = 0
                                and not exists (select 1 from transaction_split sp where sp.transaction_id = h.transaction_id)
                            union all
                            select t.rule_category_id from transactions t
                              where t.rule_category_id is not null and t.is_transfer = 0
                                and not exists (select 1 from transaction_category h where h.transaction_id = t.id)
                                and not exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
                                and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                            union all
                            select category_id from (select distinct category_id, transaction_id from transaction_split_part)
                        ) group by category_id
                        """)
                .query((rs, row) -> {
                    rows.put(rs.getLong("category_id"), rs.getLong("n"));
                    return null;
                }).list();
        return rows;
    }

    public synchronized Category add(String name, Scope scope) {
        String clean = cleanName(name);
        requireFreeName(clean, 0);
        Long id = inTransaction.execute(status -> jdbc.sql("insert into category (name, scope, archived, created_at) values (?, ?, 0, ?) returning id")
                .params(clean, scope == null ? null : scope.code(), Instant.now(clock).toString())
                .query(Long.class)
                .single());
        return category(id);
    }

    public synchronized Category rename(long id, String name) {
        String clean = cleanName(name);
        category(id);
        requireFreeName(clean, id);
        inTransaction.executeWithoutResult(status -> jdbc.sql("update category set name = ? where id = ?").params(clean, id).update());
        return category(id);
    }

    /**
     * Archived: no longer offered. Refused while a rule sets it (the count says how many; a rule that can never match, issue #538, is not
     * counted) and while a budget limit applies to it this month (issue #119: the owner removes the budget first); its past budget months stay
     * readable.
     */
    public synchronized void archive(long id) {
        category(id);
        long rules = rulesThatCanMatch(id);
        if (rules > 0) {
            throw new CategoryException(CategoryException.Reason.IN_USE, "category", rules);
        }
        if (hasBudgetNow(id)) {
            throw new CategoryException(CategoryException.Reason.BUDGET_CURRENT, "category");
        }
        String month = YearMonth.from(LocalDate.now(clock)).toString();
        inTransaction.executeWithoutResult(status -> {
            // The guard is in the statement too, so a budget set between the check and the write still stops it.
            int archived = jdbc.sql("""
                            update category set archived = 1 where id = ? and not exists (
                                select 1 from budget b where b.category_id = category.id and b.limit_cents is not null
                                and b.from_month = (select max(x.from_month) from budget x where x.category_id = category.id and x.from_month <= ?))
                            """)
                    .params(id, month)
                    .update();
            if (archived == 0) {
                throw new CategoryException(CategoryException.Reason.BUDGET_CURRENT, "category");
            }
        });
    }

    /**
     * How many rules set the category and can still match something (issue #538): a rule flagged as never matching its account (issue #359,
     * {@link RuleMatcher#contradicts}) catches nothing, so it does not stop the category being archived. It stays in place, flagged, and the rule
     * form refuses it unchanged until its category is another. The category's delete guard still counts every rule ({@link #usage}).
     */
    private long rulesThatCanMatch(long categoryId) {
        Map<Long, Scope> accountScopes = new HashMap<>();
        jdbc.sql("select id, scope from account").query((RowCallbackHandler) rs -> accountScopes.put(rs.getLong("id"), Scope.parse(rs.getString("scope"))));
        return rules().stream().filter(rule -> rule.categoryId() == categoryId)
                .filter(rule -> rule.accountId() == null || accountScopes.get(rule.accountId()) == null
                        || !RuleMatcher.contradicts(rule, accountScopes.get(rule.accountId())))
                .count();
    }

    /** How many budget rows a category has (issue #119), a removed budget and past months included; any row means it cannot be deleted. */
    public long budgetRows(long id) {
        return BudgetRows.count(jdbc, id);
    }

    /** Whether a budget limit applies to the category this month. */
    public boolean hasBudgetNow(long id) {
        return BudgetHistory.limitIn(BudgetRows.steps(jdbc, id), YearMonth.from(LocalDate.now(clock))).isPresent();
    }

    public synchronized void unarchive(long id) {
        category(id);
        inTransaction.executeWithoutResult(status -> jdbc.sql("update category set archived = 0 where id = ?").param(id).update());
    }

    /** Deletes a category nothing uses; a category in use is never deleted. */
    public synchronized void delete(long id) {
        category(id);
        Usage usage = usage(id);
        if (!usage.unused()) {
            throw new CategoryException(CategoryException.Reason.IN_USE, "category", usage.total());
        }
        long budgets = budgetRows(id);
        if (budgets > 0) {
            throw new CategoryException(CategoryException.Reason.BUDGET_HISTORY, "category", budgets);
        }
        inTransaction.executeWithoutResult(status -> {
            // The rule results under a hand choice, a split or a transfer do not count as use (issue #351): they are derived data, so they are emptied
            // here; a result that shows still stops the delete in the statement below.
            jdbc.sql("update transactions as t set rule_category_id = null, rule_id = null where t.rule_category_id = ? and not (" + RULE_RESULT_SHOWS + ")")
                    .param(id).update();
            int gone = jdbc.sql("delete from category where id = ? and not exists (select 1 from category_rule where category_id = ?)"
                            + " and not exists (select 1 from transaction_category where category_id = ?)"
                            + " and not exists (select 1 from transactions where rule_category_id = ?)"
                            + " and not exists (select 1 from transaction_split_part where category_id = ?)"
                            + " and not exists (select 1 from advance_writeoff where category_id = ?)"
                            + " and not exists (select 1 from budget where category_id = ?)"
                            + " and not exists (select 1 from fixed_cost where category_id = ?)")
                    .params(id, id, id, id, id, id, id, id)
                    .update();
            if (gone == 0) {
                throw new CategoryException(CategoryException.Reason.IN_USE, "category");
            }
        });
    }

    /** Whether {@code from} can be merged into {@code to}: another, active category of the same scope or of both scopes. */
    public void checkMerge(long from, long to) {
        if (from == to) {
            throw new CategoryException(CategoryException.Reason.SAME_CATEGORY, "category");
        }
        Category source = category(from);
        Category target = category(to);
        if (target.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        if (!target.forBoth() && target.scope() != source.scope()) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
        }
    }

    /**
     * Moves everything of {@code from} (its rules, the owner's choices, what rules gave, the parts of splits, the fixed costs that have it (issue #194) and its budget limits, which are
     * added to the target's month by month: {@link BudgetHistory#combine}) to {@code to} and removes {@code from},
     * in one short transaction. After that nothing uses the removed category, so a category in use is still never deleted.
     */
    public synchronized void merge(long from, long to) {
        checkMerge(from, to);
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("update category_rule set category_id = ?, updated_at = ? where category_id = ?").params(to, now, from).update();
            jdbc.sql("update transaction_category set category_id = ? where category_id = ?").params(to, from).update();
            jdbc.sql("update transactions set rule_category_id = ? where rule_category_id = ?").params(to, from).update();
            jdbc.sql("update transaction_split_part set category_id = ? where category_id = ?").params(to, from).update();
            jdbc.sql("update advance_writeoff set category_id = ? where category_id = ?").params(to, from).update();
            jdbc.sql("update fixed_cost set category_id = ? where category_id = ?").params(to, from).update();
            // The budgets (issue #119): the target's spending now includes the merged category's, so its limits do too.
            BudgetRows.merge(jdbc, from, to, now);
            jdbc.sql("delete from category where id = ?").param(from).update();
        });
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip().replaceAll("\\s+", " ");
        if (clean.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NAME_REQUIRED, "name");
        }
        if (clean.length() > MAX_NAME_LENGTH) {
            throw new CategoryException(CategoryException.Reason.NAME_TOO_LONG, "name");
        }
        return clean;
    }

    private void requireFreeName(String name, long exceptId) {
        String wanted = name.toLowerCase(Locale.ROOT);
        boolean taken = jdbc.sql("select id, name from category")
                .query((rs, row) -> new Object[] {rs.getLong("id"), rs.getString("name")})
                .list()
                .stream()
                .anyMatch(r -> (long) r[0] != exceptId && ((String) r[1]).toLowerCase(Locale.ROOT).equals(wanted));
        if (taken) {
            throw new CategoryException(CategoryException.Reason.NAME_TAKEN, "name");
        }
    }

    // ----- rules

    /**
     * What the form of a rule posted.
     *
     * @param counterparty text contained in the clean counterparty
     * @param iban the counterparty's IBAN
     * @param words words of the clean description, all of which must occur
     * @param hint the {@code category_hint} a private expense from the bookkeeping tool must have (compared whole, ignoring case); never the only
     *     condition of a rule (issue #171)
     */
    public record RuleInput(String counterparty, String iban, String words, Long accountId, Scope scope,
            TransactionFilter.Direction direction, long categoryId, String hint) {

        /** A rule input without a hint condition. */
        public RuleInput(String counterparty, String iban, String words, Long accountId, Scope scope,
                TransactionFilter.Direction direction, long categoryId) {
            this(counterparty, iban, words, accountId, scope, direction, categoryId, null);
        }
    }

    private static final String RULES = """
            select r.id, r.position, r.counterparty, r.counterparty_iban, r.description_words, r.account_id, r.scope, r.direction,
                   r.category_id, c.scope as category_scope, r.category_hint
            from category_rule r join category c on c.id = r.category_id
            """;

    /** The rules in the order they are tried. */
    public List<CategoryRule> rules() {
        return jdbc.sql(RULES + " order by r.position").query(CategoryService::rule).list();
    }

    public CategoryRule rule(long id) {
        return jdbc.sql(RULES + " where r.id = ?")
                .param(id)
                .query(CategoryService::rule)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "rule"));
    }

    /**
     * How many transactions a rule set, as they show (issues #151, #351): a transfer has no category (issue #96) and a hand choice or a split
     * decides over the rule, so a row the rule matched under one of those is not counted, although its rule columns stay filled; when the
     * transfer is freed or the choice or split is removed, it counts again.
     */
    public long setBy(long ruleId) {
        return jdbc.sql("select count(*) from transactions t where t.rule_id = ? and " + RULE_RESULT_SHOWS).param(ruleId).query(Long.class).single();
    }

    public synchronized CategoryRule addRule(RuleInput input) {
        RuleInput clean = validate(input);
        String now = Instant.now(clock).toString();
        Long id = inTransaction.execute(status -> jdbc.sql("""
                        insert into category_rule (position, counterparty, counterparty_iban, description_words, account_id, scope,
                            direction, category_id, updated_at, category_hint)
                        values ((select coalesce(max(position), 0) + 1 from category_rule), ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """)
                .params(clean.counterparty(), clean.iban(), clean.words(), clean.accountId(), code(clean.scope()), directionCode(clean.direction()),
                        clean.categoryId(), now, clean.hint())
                .query(Long.class)
                .single());
        return rule(id);
    }

    /** Changes a rule. The transactions it already set stay as they are until the rules are applied. */
    public synchronized CategoryRule updateRule(long id, RuleInput input) {
        rule(id);
        RuleInput clean = validate(input);
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> jdbc.sql("""
                        update category_rule set counterparty = ?, counterparty_iban = ?, description_words = ?, account_id = ?, scope = ?,
                            direction = ?, category_id = ?, updated_at = ?, category_hint = ?
                        where id = ?
                        """)
                .params(clean.counterparty(), clean.iban(), clean.words(), clean.accountId(), code(clean.scope()), directionCode(clean.direction()),
                        clean.categoryId(), now, clean.hint(), id)
                .update());
        return rule(id);
    }

    /**
     * The rules the rules page flags as never matching (issue #359): limited to an account whose current scope their scope limit or their
     * category's scope contradicts ({@link RuleMatcher#contradicts}), in rule order. Every account counts, archived ones too. Read only.
     */
    public List<CategoryRule> neverMatchingRules() {
        Map<Long, Scope> accountScopes = new HashMap<>();
        jdbc.sql("select id, scope from account").query((RowCallbackHandler) rs -> accountScopes.put(rs.getLong("id"), Scope.parse(rs.getString("scope"))));
        return rules().stream().filter(rule -> rule.accountId() != null && accountScopes.get(rule.accountId()) != null
                && RuleMatcher.contradicts(rule, accountScopes.get(rule.accountId()))).toList();
    }

    /**
     * The flagged rules whose limit {@link #clearAccountLimits} may remove (issue #537): not the ones that set an archived category. Freeing such a
     * rule would make it start setting a category that is no longer offered, which the rule form refuses; they stay flagged until the owner
     * picks another category for them or deletes them.
     */
    public List<CategoryRule> clearableRules() {
        Set<Long> archived = new HashSet<>(jdbc.sql("select id from category where archived = 1").query(Long.class).list());
        return neverMatchingRules().stream().filter(rule -> !archived.contains(rule.categoryId())).toList();
    }

    /** What {@link #clearAccountLimits} did: {@code cleared} is false when the flagged rules were no longer the ones shown, and nothing was changed. */
    public record LimitsCleared(boolean cleared, int count) {
    }

    /**
     * Removes the account limit of the flagged rules that {@link #clearableRules} lists, in one step (issue #537, the way #503 does it for rows): only when
     * they are exactly {@code shown}, the ids the owner saw and confirmed, else nothing is changed. Each such rule then applies to
     * every account of the scope its own limits name, as a rule without an account limit does. Nothing else of a rule changes, no transaction
     * changes until the owner applies the rules, and no rule is deleted (hard rule 10). Nothing here logs.
     */
    public synchronized LimitsCleared clearAccountLimits(Set<Long> shown) {
        LimitsCleared cleared = inTransaction.execute(status -> {
            List<CategoryRule> flagged = clearableRules();
            if (shown.isEmpty() || !flagged.stream().map(CategoryRule::id).collect(Collectors.toSet()).equals(shown)) {
                return new LimitsCleared(false, 0);
            }
            String now = Instant.now(clock).toString();
            int count = 0;
            for (CategoryRule rule : flagged) {
                count += jdbc.sql("update category_rule set account_id = null, updated_at = ? where id = ? and account_id = ?")
                        .params(now, rule.id(), rule.accountId())
                        .update();
            }
            return new LimitsCleared(true, count);
        });
        return cleared == null ? new LimitsCleared(false, 0) : cleared;
    }

    /** Swaps the rule with the one before it (or after it) in the order; false when it is already first (last). */
    public synchronized boolean move(long id, boolean up) {
        List<CategoryRule> rules = rules();
        int index = -1;
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).id() == id) {
                index = i;
            }
        }
        if (index < 0) {
            throw new CategoryException(CategoryException.Reason.NOT_FOUND, "rule");
        }
        int other = up ? index - 1 : index + 1;
        if (other < 0 || other >= rules.size()) {
            return false;
        }
        CategoryRule a = rules.get(index);
        CategoryRule b = rules.get(other);
        inTransaction.executeWithoutResult(status -> {
            // The positions are unique: park one rule on a free number while the two swap.
            jdbc.sql("update category_rule set position = (select max(position) + 1 from category_rule) where id = ?").param(a.id()).update();
            jdbc.sql("update category_rule set position = ? where id = ?").params(a.position(), b.id()).update();
            jdbc.sql("update category_rule set position = ? where id = ?").params(b.position(), a.id()).update();
        });
        return true;
    }

    /**
     * Deletes a rule. The transactions it set become uncategorised (their rule columns are emptied and they stay checked): the other
     * rules are not run again behind the owner's back, applying the rules is the one way existing transactions change. Returns how many
     * transactions it had set.
     */
    public synchronized long deleteRule(long id) {
        rule(id);
        Long cleared = inTransaction.execute(status -> {
            int count = jdbc.sql("update transactions set rule_id = null, rule_category_id = null where rule_id = ?").param(id).update();
            jdbc.sql("delete from category_rule where id = ?").param(id).update();
            return (long) count;
        });
        return cleared == null ? 0 : cleared;
    }

    private RuleInput validate(RuleInput input) {
        String counterparty = text(input.counterparty(), "counterparty");
        String words = text(input.words(), "words");
        String hint = text(input.hint(), "hint");
        if (hint != null) {
            hint = RuleMatcher.fold(hint);
        }
        String iban = null;
        if (input.iban() != null && !input.iban().isBlank()) {
            iban = RuleMatcher.compact(input.iban());
            if (!AccountService.isValidIban(iban)) {
                throw new CategoryException(CategoryException.Reason.IBAN_INVALID, "iban");
            }
        }
        if (counterparty == null && words == null && iban == null) {
            throw new CategoryException(CategoryException.Reason.NO_MATCH_FIELD, "counterparty");
        }
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(input.categoryId())
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        Scope accountScope = null;
        if (input.accountId() != null) {
            String scope = jdbc.sql("select scope from account where id = ?").param(input.accountId()).query(String.class).optional().orElse(null);
            if (scope == null) {
                throw new CategoryException(CategoryException.Reason.UNKNOWN_ACCOUNT, "account");
            }
            accountScope = Scope.parse(scope);
        }
        if (input.scope() != null && !category.appliesTo(input.scope())) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "scope");
        }
        if (accountScope != null && !category.appliesTo(accountScope)) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "account");
        }
        if (accountScope != null && input.scope() != null && accountScope != input.scope()) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "account");
        }
        return new RuleInput(counterparty, iban, words, input.accountId(), input.scope(), input.direction(), input.categoryId(), hint);
    }

    private static String text(String text, String field) {
        String clean = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.length() > MAX_TEXT_LENGTH) {
            throw new CategoryException(CategoryException.Reason.TEXT_TOO_LONG, field);
        }
        return clean;
    }

    // ----- what the owner chose by hand

    /**
     * Binds a hand-choice write to the scope of the row's account as it is when the write runs (issue #501): the category is for both scopes
     * ({@code ? is null}) or its scope is the account's now. The scope the caller read before the write transaction can be one change old;
     * this is checked in the statement itself, so a scope change that committed in between lets nothing of the old scope in. Two parameters
     * follow the others, both the scope code of the category (null for both scopes), see {@link #scopeCode}.
     */
    private static final String FITS_SCOPE_NOW = " and (? is null or ? = (select a.scope from account a where a.id = t.account_id))";

    private static String scopeCode(Category category) {
        return category.scope() == null ? null : category.scope().code();
    }

    /**
     * Sets the category of one transaction by hand: from then on it wins over every rule, and nothing but {@link #removeHand} takes it away
     * (hard rule 10). The category must exist, be active and fit the scope of the transaction's account.
     */
    public synchronized void setHand(long transactionId, long categoryId) {
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(categoryId)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        String scope = jdbc.sql("select a.scope from transactions t join account a on a.id = t.account_id where t.id = ?")
                .param(transactionId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        if (!category.appliesTo(Scope.parse(scope))) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
        }
        // A transfer between own accounts has no category (issue #96); a choice made earlier stays and shows again if it stops being one.
        if (jdbc.sql("select is_transfer from transactions where id = ?").param(transactionId).query(Integer.class).single() == 1) {
            throw new CategoryException(CategoryException.Reason.TRANSFER, "transaction");
        }
        String now = Instant.now(clock).toString();
        String code = scopeCode(category);
        inTransaction.executeWithoutResult(status -> {
            int written = jdbc.sql("""
                            insert into transaction_category (transaction_id, category_id, set_at)
                            select t.id, ?, ? from transactions t where t.id = ?""" + FITS_SCOPE_NOW + """

                            on conflict (transaction_id) do update set category_id = excluded.category_id, set_at = excluded.set_at
                            """)
                    .params(categoryId, now, transactionId, code, code)
                    .update();
            if (written == 0) {
                // The account's scope changed since it was read (issue #501), or the row is gone: nothing was written, so the rollback is empty.
                boolean exists = jdbc.sql("select count(*) from transactions where id = ?").param(transactionId).query(Long.class).single() > 0;
                throw new CategoryException(exists ? CategoryException.Reason.SCOPE_CONFLICT : CategoryException.Reason.NOT_FOUND, exists ? "category" : "transaction");
            }
            // A transaction with a category is not "left uncategorised" any more (issue #92).
            jdbc.sql("delete from transaction_review_skip where transaction_id = ?").param(transactionId).update();
            // A category chosen by hand replaces "no category" chosen by hand (issue #144).
            jdbc.sql("delete from transaction_no_category where transaction_id = ?").param(transactionId).update();
        });
        fileFamiliarAfterChoice();
    }

    /**
     * Says by hand that one transaction has no category (issue #144): from then on no rule, pass or apply gives it one, and nothing but
     * {@link #removeHand} or {@link #setHand} takes the choice away (hard rule 10). Unlike a category choice, the rule columns of the row are
     * emptied, so every reader of the category of a row already sees none. Refused for an unknown transaction and for a transfer between own
     * accounts, as {@link #setHand} is; a pending row and a split row are allowed.
     */
    public synchronized void setNone(long transactionId) {
        Integer transfer = jdbc.sql("select is_transfer from transactions where id = ?").param(transactionId).query(Integer.class).optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        if (transfer == 1) {
            throw new CategoryException(CategoryException.Reason.TRANSFER, "transaction");
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into transaction_no_category (transaction_id, set_at) values (?, ?)
                            on conflict (transaction_id) do update set set_at = excluded.set_at
                            """)
                    .params(transactionId, now)
                    .update();
            jdbc.sql("delete from transaction_category where transaction_id = ?").param(transactionId).update();
            jdbc.sql("delete from transaction_review_skip where transaction_id = ?").param(transactionId).update();
            jdbc.sql("update transactions set rule_category_id = null, rule_id = null, rules_checked = 1 where id = ?").param(transactionId).update();
        });
    }

    /**
     * Takes the owner's choice (a category, or "no category") away and runs the rules on that one transaction right away; a payment that was
     * filed automatically before the choice has that category again. The rule result is
     * written only if the row still shows the values it was read with (issue #344); if a delivery changed them in between, the row stays at 0 and
     * the {@link #categoriseNew} after that delivery gives it its result.
     */
    public synchronized void removeHand(long transactionId) {
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("delete from transaction_category where transaction_id = ?").param(transactionId).update();
            jdbc.sql("delete from transaction_no_category where transaction_id = ?").param(transactionId).update();
        });
        List<CategoryRule> rules = rules();
        List<Row> rows = jdbc.sql(ROW_SELECT + " where t.id = ? and t.clean_version is not null").param(transactionId).query(CategoryService::row).list();
        if (rows.isEmpty()) {
            return;
        }
        Row row = rows.getFirst();
        Outcome outcome = outcome(rules, categoriesById(), row);
        inTransaction.executeWithoutResult(status -> jdbc.sql("update transactions as t set rule_category_id = ?, rule_id = ?, rules_checked = 1 where t.id = ? and "
                        + READ_VALUES_UNCHANGED)
                .params(concat(new Object[] {outcome.categoryId(), outcome.ruleId(), transactionId}, readValues(row.subject())))
                .update());
        fileFamiliarAfterChoice();
    }

    // ----- choices exactly as they are stored, to put one back (docs/decisions/ai-assistant.md)

    /** What the owner chose for a transaction, or that there is no choice. */
    public enum ChoiceKind {
        CATEGORY, NO_CATEGORY, LEFT, NONE
    }

    /**
     * The stored choice of one transaction.
     *
     * @param categoryId the chosen category; without a choice, the one the app filed it under by itself, or null
     * @param at when it was chosen, as it is stored; null without a choice
     */
    public record StoredChoice(ChoiceKind kind, Long categoryId, String at) {

        /** The same choice, made at the same moment. What the app filed by itself in the meantime is no choice. */
        public boolean same(StoredChoice other) {
            return kind == other.kind && Objects.equals(at, other.at) && (kind == ChoiceKind.NONE || Objects.equals(categoryId, other.categoryId));
        }
    }

    /** One transaction whose choice went from {@code before} to {@code after}. */
    public record ChoiceChange(long transactionId, StoredChoice before, StoredChoice after) {
    }

    /** The transactions that got this category by hand at exactly this moment: the time every row of one write shares. */
    public List<Long> chosenAt(Instant at, long categoryId) {
        return jdbc.sql("select transaction_id from transaction_category where set_at = ? and category_id = ? order by transaction_id").params(at.toString(), categoryId)
                .query(Long.class).list();
    }

    /** The stored choices of these transactions; one that does not exist is left out. */
    public Map<Long, StoredChoice> storedChoices(Collection<Long> ids) {
        Map<Long, StoredChoice> found = new LinkedHashMap<>();
        for (long id : ids) {
            jdbc.sql("""
                            select h.category_id, h.set_at, m.set_at as none_at, s.set_at as left_at, case when t.rule_id is null then t.rule_category_id end as filed
                            from transactions t left join transaction_category h on h.transaction_id = t.id
                              left join transaction_no_category m on m.transaction_id = t.id left join transaction_review_skip s on s.transaction_id = t.id
                            where t.id = ?
                            """)
                    .param(id)
                    .query((rs, n) -> {
                        long category = rs.getLong("category_id");
                        if (!rs.wasNull()) {
                            return new StoredChoice(ChoiceKind.CATEGORY, category, rs.getString("set_at"));
                        }
                        if (rs.getString("none_at") != null) {
                            return new StoredChoice(ChoiceKind.NO_CATEGORY, null, rs.getString("none_at"));
                        }
                        if (rs.getString("left_at") != null) {
                            return new StoredChoice(ChoiceKind.LEFT, null, rs.getString("left_at"));
                        }
                        long filed = rs.getLong("filed");
                        return new StoredChoice(ChoiceKind.NONE, rs.wasNull() ? null : filed, null);
                    })
                    .optional().ifPresent(choice -> found.put(id, choice));
        }
        return found;
    }

    /**
     * Puts choices back exactly as they were, all in one step, so that none of them is judged beside the ones that are still to be put back. A transaction
     * whose choice is not the one of {@code after} any more was changed by the owner since and is left alone (hard rule 10), and so is one that became a
     * split, a transfer or a repayment, and one whose category of before is gone or belongs to the other scope now. What the app filed by itself because of the
     * change ({@code filed}, under {@code filedAs}) goes back to the inbox. Returns how many choices were put back. The caller files what waits afterwards
     * ({@link #fileWaiting}).
     */
    public synchronized int putBack(List<ChoiceChange> changes, Collection<Long> filed, Long filedAs) {
        Integer done = inTransaction.execute(status -> {
            for (long id : filed) {
                jdbc.sql("update transactions set rule_category_id = null where id = ? and rule_id is null and rule_category_id = ?").params(id, filedAs).update();
            }
            List<CategoryRule> rules = rules();
            Map<Long, Category> byId = categoriesById();
            int count = 0;
            for (ChoiceChange change : changes) {
                long id = change.transactionId();
                StoredChoice now = storedChoices(List.of(id)).get(id);
                if (now != null && now.same(change.after()) && mayPutBack(id, change.before(), byId)) {
                    restore(id, change.before(), rules, byId);
                    count++;
                }
            }
            return count;
        });
        LOG.info("Put back {} choices of a category", done);
        return done == null ? 0 : done;
    }

    private boolean mayPutBack(long id, StoredChoice before, Map<Long, Category> byId) {
        String scope = jdbc.sql("""
                        select a.scope from transactions t join account a on a.id = t.account_id where t.id = ? and t.is_transfer = 0
                          and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                          and not exists (select 1 from advance_settlement r where r.transaction_id = t.id)
                        """)
                .param(id).query(String.class).optional().orElse(null);
        Category category = before.categoryId() == null ? null : byId.get(before.categoryId());
        return scope != null && (before.kind() != ChoiceKind.CATEGORY || category != null && category.appliesTo(Scope.parse(scope)));
    }

    private void restore(long id, StoredChoice before, List<CategoryRule> rules, Map<Long, Category> byId) {
        jdbc.sql("delete from transaction_category where transaction_id = ?").param(id).update();
        jdbc.sql("delete from transaction_no_category where transaction_id = ?").param(id).update();
        jdbc.sql("delete from transaction_review_skip where transaction_id = ?").param(id).update();
        switch (before.kind()) {
            case CATEGORY -> jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, ?)")
                    .params(id, before.categoryId(), before.at()).update();
            case NO_CATEGORY -> {
                jdbc.sql("insert into transaction_no_category (transaction_id, set_at) values (?, ?)").params(id, before.at()).update();
                jdbc.sql("update transactions set rule_category_id = null, rule_id = null, rules_checked = 1 where id = ?").param(id).update();
            }
            case LEFT, NONE -> {
                if (before.kind() == ChoiceKind.LEFT) {
                    jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, ?)").params(id, before.at()).update();
                }
                // As the row was: the rules decide, and without a match the category the app had filed it under.
                jdbc.sql("update transactions set rule_category_id = ?, rule_id = null where id = ?")
                        .params(Arrays.asList(before.categoryId() != null && byId.containsKey(before.categoryId()) ? before.categoryId() : null, id)).update();
                jdbc.sql(ROW_SELECT + " where t.id = ? and t.clean_version is not null").param(id).query(CategoryService::row).optional().ifPresent(row -> {
                    Outcome outcome = outcome(rules, byId, row);
                    jdbc.sql("update transactions set rule_category_id = ?, rule_id = ?, rules_checked = 1 where id = ?")
                            .params(Arrays.asList(outcome.categoryId(), outcome.ruleId(), id)).update();
                });
            }
        }
    }

    // ----- rows whose chosen category would not fit a new scope of their account (issue #358)

    /** One row whose hand choice or split holds a category of the other scope: {@code categories} are the names that do not fit. */
    public record OutOfScopeRow(long transactionId, LocalDate bookingDate, String counterparty, List<String> categories, boolean split) {
    }

    /** How many such rows there are, and the first of them, newest first. */
    public record OutOfScopeChoices(long total, List<OutOfScopeRow> rows) {
    }

    /**
     * The rows of an account that the owner categorised by hand or split with a category whose scope is not {@code newScope} (a category for both
     * scopes never counts), for the warning before a scope change. A hand choice hidden by a split does not count: the split decides the row.
     * A rule result never counts, and neither does a transfer between own accounts: it shows no category and the owner cannot remove a choice under
     * it (issue #531). Read-only: nothing the owner entered is changed (hard rule 10). Nothing here logs.
     */
    public OutOfScopeChoices outOfScopeChoices(long accountId, Scope newScope, int limit) {
        return outOfScopeChoices(accountId, newScope, limit, List.of());
    }

    /**
     * As above, and also the rows of {@code others} (transactions of any account, already known to hold a choice of another scope than their
     * own account's, see {@link TransferService#withChoiceOfAnotherScope}), each judged against the scope of its own account.
     */
    private OutOfScopeChoices outOfScopeChoices(long accountId, Scope newScope, int limit, Collection<Long> others) {
        List<Long> extra = others.isEmpty() ? List.of(-1L) : List.copyOf(others);
        String hits = """
                select t.id from transactions t
                  join transaction_category tc on tc.transaction_id = t.id join category c on c.id = tc.category_id
                 where t.account_id = :account and t.is_transfer = 0 and c.scope is not null and c.scope <> :scope
                   and not exists (select 1 from transaction_split s where s.transaction_id = t.id)
                union
                select t.id from transactions t
                  join transaction_split_part p on p.transaction_id = t.id join category c on c.id = p.category_id
                 where t.account_id = :account and t.is_transfer = 0 and c.scope is not null and c.scope <> :scope
                union
                select t.id from transactions t where t.id in (:extra)
                """;
        long total = jdbc.sql("select count(*) from (" + hits + ")").param("account", accountId).param("scope", newScope.code()).param("extra", extra)
                .query(Long.class).single();
        if (total == 0 || limit <= 0) {
            return new OutOfScopeChoices(total, List.of());
        }
        record Head(long id, LocalDate date, String counterparty, boolean split) {
        }
        List<Head> heads = jdbc.sql("select t.id, t.booking_date, " + SHOWN_COUNTERPARTY + " as counterparty, "
                        + "exists (select 1 from transaction_split s where s.transaction_id = t.id) as is_split "
                        + "from transactions t where t.id in (" + hits + ") order by t.booking_date desc, t.id desc limit :limit")
                .param("account", accountId).param("scope", newScope.code()).param("extra", extra).param("limit", limit)
                .query((rs, i) -> new Head(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), rs.getString("counterparty"),
                        rs.getInt("is_split") == 1))
                .list();
        Map<Long, List<String>> names = new HashMap<>();
        List<Long> ids = heads.stream().map(Head::id).toList();
        // The scope a row is judged against: the new one on the account being changed, the own account's on any other.
        jdbc.sql("""
                        select x.id, x.name from (
                          select tc.transaction_id as id, c.name, 0 as position from transaction_category tc join category c on c.id = tc.category_id
                            join transactions t on t.id = tc.transaction_id join account a on a.id = t.account_id
                           where c.scope is not null and c.scope <> case when t.account_id = :account then :scope else a.scope end
                             and not exists (select 1 from transaction_split s where s.transaction_id = tc.transaction_id)
                          union all
                          select p.transaction_id, c.name, p.position from transaction_split_part p join category c on c.id = p.category_id
                            join transactions t on t.id = p.transaction_id join account a on a.id = t.account_id
                           where c.scope is not null and c.scope <> case when t.account_id = :account then :scope else a.scope end
                        ) x where x.id in (:ids) order by x.id, x.position
                        """)
                .param("account", accountId).param("scope", newScope.code()).param("ids", ids)
                .query((RowCallbackHandler) rs -> {
                    List<String> list = names.computeIfAbsent(rs.getLong("id"), k -> new ArrayList<>());
                    if (!list.contains(rs.getString("name"))) {
                        list.add(rs.getString("name"));
                    }
                });
        List<OutOfScopeRow> rows = heads.stream()
                .map(h -> new OutOfScopeRow(h.id(), h.date(), h.counterparty() == null ? "" : h.counterparty().strip(), names.getOrDefault(h.id(), List.of()), h.split()))
                .toList();
        return new OutOfScopeChoices(total, rows);
    }

    /** A rule limited to an account that its limits no longer fit: {@code number} is its place in the rules page (not the stored position). */
    public record OutOfScopeRule(long ruleId, int number, String categoryName) {
    }

    /**
     * The rules limited to {@code accountId} that could never match it once it has {@code newScope} (issue #359), in rule order, for the warning
     * before a scope change. Read-only: no rule is changed or deleted (hard rule 10). Nothing here logs.
     */
    public List<OutOfScopeRule> outOfScopeRules(long accountId, Scope newScope) {
        List<CategoryRule> all = rules();
        Map<Long, String> names = new HashMap<>();
        jdbc.sql("select id, name from category").query((RowCallbackHandler) rs -> names.put(rs.getLong("id"), rs.getString("name")));
        List<OutOfScopeRule> found = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            CategoryRule rule = all.get(i);
            if (rule.accountId() != null && rule.accountId() == accountId && RuleMatcher.contradicts(rule, newScope)) {
                found.add(new OutOfScopeRule(rule.id(), i + 1, names.getOrDefault(rule.categoryId(), "")));
            }
        }
        return found;
    }

    private Set<Long> flaggedTransfers() {
        return new HashSet<>(jdbc.sql("select id from transactions where is_transfer = 1").query(Long.class).list());
    }

    /** A scope change that {@link #saveUnlessScopeBlocked} refused: {@code choices} are the rows that block it. Nothing was saved. */
    public static class ScopeChangeRefused extends RuntimeException {
        private final transient OutOfScopeChoices choices;

        ScopeChangeRefused(OutOfScopeChoices choices) {
            super("refused: scope change blocked by " + choices.total() + " rows");
            this.choices = choices;
        }

        public OutOfScopeChoices choices() {
            return choices;
        }
    }

    /**
     * Runs {@code save} (the update of the account) in one transaction, but refuses with {@link ScopeChangeRefused}, saving nothing, when it
     * changes the account's scope while a hand choice or split part of the old scope is left on it (issue #531: they would count as spending of
     * the other scope). The check and the save are one transaction, and {@code synchronized} like the writers of the owner's choices, so a
     * choice cannot slip in between and a request that skipped the form cannot get past it. The accounts package stays free of category
     * knowledge: the caller hands the save in. The check runs after the save and a transfer recognition of the new scope, in the same transaction
     * (the scope decides which rows are transfers). {@code limit} is how many blocking rows the refusal carries.
     */
    public synchronized <T> T saveUnlessScopeBlocked(long accountId, Scope newScope, int limit, java.util.function.Supplier<T> save) {
        return inTransaction.execute(status -> {
            String current = jdbc.sql("select scope from account where id = ?").param(accountId).query(String.class).optional().orElse(null);
            T saved = save.get();
            if (current != null && !current.equals(newScope.code())) {
                // Whether a row is a transfer depends on the scope of its account (a move business to private never is one), so the
                // recognition runs on the new scope inside this transaction before the check: a row it un-flags counts, and a refusal
                // rolls the account and the recognition back together. A failure of the recognition refuses the change as well.
                // The recognition re-evaluates every account, so it can also un-flag rows of the other side of a pair: those count too when
                // their hidden choice is of another scope than their own account's.
                OutOfScopeChoices blocking = blockersAfterRecognition(accountId, newScope, limit);
                if (blocking.total() > 0) {
                    throw new ScopeChangeRefused(blocking);
                }
            }
            return saved;
        });
    }

    /**
     * Runs {@code save} in one transaction, but refuses with {@link ScopeChangeRefused}, saving nothing, when it ends with a row that was a transfer
     * and is not one any more while that row carries a hand choice or split part of another scope than its own account's (issue #603, as #531 does for
     * an account's scope): it would count as spending of that account under a category of the other scope. For the changes of the list of own IBANs
     * that run the transfer recognition (removing an entry, changing its scope); the accounts package stays free of category knowledge, so the caller
     * hands the save in. {@code synchronized} like the writers of the owner's choices, so a choice cannot slip in between. {@code limit} is how many
     * blocking rows the refusal carries.
     */
    public synchronized <T> T saveUnlessItFreesChoices(int limit, java.util.function.Supplier<T> save) {
        return inTransaction.execute(status -> {
            Set<Long> transfersBefore = flaggedTransfers();
            T saved = save.get();
            transfersBefore.removeAll(flaggedTransfers());
            List<Long> freed = transfers.withChoiceOfAnotherScope(transfersBefore);
            if (!freed.isEmpty()) {
                // No account is being changed: the rows are all judged against the scope of their own account.
                throw new ScopeChangeRefused(outOfScopeChoices(-1L, Scope.PRIVATE, limit, freed));
            }
            return saved;
        });
    }

    /**
     * The rows that would block a change of the account's scope to {@code newScope}, worked out on the database as it is now: the recognition of
     * transfers of the new scope has to have run (the scope decides which rows are transfers), so the caller calls this inside a transaction after
     * the account has the new scope. The rows are those {@link #outOfScopeChoices} finds on the account plus those of any account that the
     * recognition un-flagged and that now show a choice of another scope than their own account's.
     */
    private OutOfScopeChoices blockersAfterRecognition(long accountId, Scope newScope, int limit) {
        Set<Long> transfersBefore = flaggedTransfers();
        transfers.recognise();
        transfersBefore.removeAll(flaggedTransfers());
        return outOfScopeChoices(accountId, newScope, limit, transfers.withChoiceOfAnotherScope(transfersBefore));
    }

    // ----- a way out of a refused scope change (issue #503, docs/decisions/503-scope-change-way-out.md)

    /**
     * What clearing the choices that block a scope change removes: the ids of the hand choices, the ids of the splits (a split goes as a whole: a split
     * with a part missing would not add up), how many parts those splits hold in all kinds, and the splits that stay because a repayment is linked to
     * one of their advances (the owner unlinks that first, issue #156).
     */
    public record ClearPlan(List<Long> choiceIds, List<Long> splitIds, long parts, List<Long> keptIds) {

        public ClearPlan {
            choiceIds = List.copyOf(choiceIds);
            splitIds = List.copyOf(splitIds);
            keptIds = List.copyOf(keptIds);
        }

        public long choices() {
            return choiceIds.size();
        }

        public long splits() {
            return splitIds.size();
        }

        public long kept() {
            return keptIds.size();
        }

        public boolean isEmpty() {
            return choiceIds.isEmpty() && splitIds.isEmpty();
        }
    }

    /** The rows that block a scope change as the refusal lists them (at most {@code limit} of them), and what clearing them would remove. */
    public record ScopeChangeBlock(OutOfScopeChoices choices, ClearPlan plan) {
    }

    /**
     * What would block changing the scope of the account to {@code newScope}, found the way the save finds it: the account gets the new scope and
     * the transfers are recognised again inside a transaction that is always rolled back, so nothing is written (hard rule 10). Unlike
     * {@link #outOfScopeChoices(long, Scope, int)} it also sees the transfer rows the new scope un-flags (issue #503), so the owner who confirms a
     * warning about rules is not refused for one of them afterwards. Nothing here logs.
     */
    public synchronized ScopeChangeBlock scopeChangeBlock(long accountId, Scope newScope, int limit) {
        ScopeChangeBlock found = inTransaction.execute(status -> {
            status.setRollbackOnly();
            return blockAfterScopeChange(accountId, newScope, limit);
        });
        return found == null ? new ScopeChangeBlock(new OutOfScopeChoices(0, List.of()), new ClearPlan(List.of(), List.of(), 0, List.of())) : found;
    }

    private ScopeChangeBlock blockAfterScopeChange(long accountId, Scope newScope, int limit) {
        String current = jdbc.sql("select scope from account where id = ?").param(accountId).query(String.class).optional().orElse(null);
        if (current == null || current.equals(newScope.code())) {
            return new ScopeChangeBlock(new OutOfScopeChoices(0, List.of()), new ClearPlan(List.of(), List.of(), 0, List.of()));
        }
        jdbc.sql("update account set scope = ? where id = ?").params(newScope.code(), accountId).update();
        OutOfScopeChoices all = blockersAfterRecognition(accountId, newScope, Integer.MAX_VALUE);
        List<Long> ids = all.rows().stream().map(OutOfScopeRow::transactionId).toList();
        OutOfScopeChoices shown = new OutOfScopeChoices(all.total(), all.rows().subList(0, (int) Math.min(Math.max(limit, 0), all.rows().size())));
        return new ScopeChangeBlock(shown, clearPlan(accountId, newScope, ids));
    }

    /** What clearing the choices of these blocking rows removes. The scope a row is judged against is the new one on the changed account, the own account's on any other. */
    private ClearPlan clearPlan(long accountId, Scope newScope, List<Long> ids) {
        if (ids.isEmpty()) {
            return new ClearPlan(List.of(), List.of(), 0, List.of());
        }
        String judged = "case when t.account_id = :account then :scope else a.scope end";
        Set<Long> splitting = new HashSet<>(jdbc.sql("select p.transaction_id from transaction_split_part p join category c on c.id = p.category_id "
                        + "join transactions t on t.id = p.transaction_id join account a on a.id = t.account_id "
                        + "where p.transaction_id in (:ids) and c.scope is not null and c.scope <> " + judged)
                .param("account", accountId).param("scope", newScope.code()).param("ids", ids).query(Long.class).list());
        Set<Long> kept = new HashSet<>(jdbc.sql("select distinct a.transaction_id from split_advance a where a.transaction_id in (:ids)"
                        + " and (exists (select 1 from advance_settlement s where s.advance_id = a.id)"
                        + " or exists (select 1 from advance_writeoff w where w.advance_id = a.id))").param("ids", ids).query(Long.class).list());
        kept.retainAll(splitting);
        splitting.removeAll(kept);
        Set<Long> hasSplit = new HashSet<>(jdbc.sql("select transaction_id from transaction_split where transaction_id in (:ids)").param("ids", ids)
                .query(Long.class).list());
        List<Long> choices = jdbc.sql("select tc.transaction_id from transaction_category tc join category c on c.id = tc.category_id "
                        + "join transactions t on t.id = tc.transaction_id join account a on a.id = t.account_id "
                        + "where tc.transaction_id in (:ids) and c.scope is not null and c.scope <> " + judged + " order by tc.transaction_id")
                .param("account", accountId).param("scope", newScope.code()).param("ids", ids).query(Long.class).list().stream()
                // A hand choice under a split does not count while the split stays; it counts as soon as the split goes, so it goes with it.
                .filter(id -> !hasSplit.contains(id) || splitting.contains(id))
                .toList();
        List<Long> splits = splitting.stream().sorted().toList();
        long parts = 0;
        if (!splits.isEmpty()) {
            parts = jdbc.sql("select (select count(*) from transaction_split_part where transaction_id in (:ids))"
                            + " + (select count(*) from split_no_category_part where transaction_id in (:ids))"
                            + " + (select count(*) from split_advance where transaction_id in (:ids))")
                    .param("ids", splits).query(Long.class).single();
        }
        return new ClearPlan(choices, splits, parts, kept.stream().sorted().toList());
    }

    /**
     * Clears the choices that block changing the scope of the account to {@code newScope} (issue #503), in one write transaction and nothing else:
     * the hand category choices of the blocking rows, and the splits that hold a category of the other scope (a split goes as a whole; the hand choice
     * under it goes too when it would block once the split is gone). A split with a repayment linked to one of its advances stays, and is in
     * {@link ClearPlan#keptIds()}. A rule, another choice and any other split are not touched, and the account is not changed: the owner saves the
     * scope change afterwards, as before. The owner starts this, so it is not a loss under hard rule 10. Logs counts only.
     */
    public synchronized ClearPlan clearScopeBlockers(long accountId, Scope newScope) {
        return clearScopeBlockers(accountId, newScope, -1, -1).orElseThrow();
    }

    /**
     * As above, but only when what would be cleared is still what the owner confirmed: {@code expectedChoices} hand choices and {@code expectedSplits}
     * splits (a negative number is not checked). When it differs (something changed since the confirmation page was built) nothing is cleared and the
     * result is empty, so the owner sees the new numbers first.
     */
    public synchronized Optional<ClearPlan> clearScopeBlockers(long accountId, Scope newScope, long expectedChoices, long expectedSplits) {
        // The blockers are found under the new scope in a transaction that is rolled back; the clearing is a second one.
        ClearPlan found = scopeChangeBlock(accountId, newScope, 0).plan();
        if (expectedChoices >= 0 && expectedSplits >= 0 && (found.choices() != expectedChoices || found.splits() != expectedSplits)) {
            return Optional.empty();
        }
        if (found.isEmpty()) {
            return Optional.of(found);
        }
        inTransaction.executeWithoutResult(status -> {
            found.choiceIds().forEach(id -> jdbc.sql("delete from transaction_category where transaction_id = ?").param(id).update());
            found.splitIds().forEach(this::deleteSplitRows);
        });
        LOG.info("Cleared {} hand choices and {} splits that blocked a scope change", found.choices(), found.splits());
        return Optional.of(found);
    }

    /** Removes a split with all its parts of every kind; the caller has checked that no repayment is linked to it. */
    private void deleteSplitRows(long transactionId) {
        jdbc.sql("delete from transaction_split_part where transaction_id = ?").param(transactionId).update();
        jdbc.sql("delete from split_advance where transaction_id = ?").param(transactionId).update();
        jdbc.sql("delete from split_no_category_part where transaction_id = ?").param(transactionId).update();
        jdbc.sql("delete from transaction_split where transaction_id = ?").param(transactionId).update();
    }

    // ----- the splits whose amount changed (issue #154)

    /**
     * One split whose transaction no longer has the amount it was made for: the figures as read now, nothing adjusted ({@code madeForCents} is what
     * the owner split, {@code currentCents} what the transaction says now, both signed like the transaction).
     */
    public record SplitReviewRow(long transactionId, LocalDate bookingDate, String counterparty, long accountId, String accountName, long madeForCents,
            long currentCents) {
    }

    /** The splits that need review ({@link Split#needsReview()}) on a transaction its source still reports: newest booking first. Read-only; nothing here logs. */
    public List<SplitReviewRow> splitsNeedingReview() {
        return jdbc.sql("select t.id, t.booking_date, " + SHOWN_COUNTERPARTY + " as counterparty, t.account_id, a.name as account_name, "
                        + "s.amount_cents as made, t.amount_cents as now_cents "
                        + "from transaction_split s join transactions t on t.id = s.transaction_id join account a on a.id = t.account_id "
                        + "where s.amount_cents <> t.amount_cents and t.no_longer_reported_at is null order by t.booking_date desc, t.id desc")
                .query((rs, i) -> new SplitReviewRow(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")),
                        rs.getString("counterparty") == null ? "" : rs.getString("counterparty").strip(), rs.getLong("account_id"),
                        rs.getString("account_name"), rs.getLong("made"), rs.getLong("now_cents")))
                .list();
    }

    /** How many splits need review: the same rule as {@link #splitsNeedingReview()}, for the overview. */
    public long splitReviewCount() {
        return jdbc.sql("select count(*) from transaction_split s join transactions t on t.id = s.transaction_id "
                        + "where s.amount_cents <> t.amount_cents and t.no_longer_reported_at is null")
                .query(Long.class).single();
    }

    // ----- a transaction split over several categories (issue #99, docs/decisions/99-splits.md)

    /**
     * Splits one transaction over several categories, or replaces its split (saving it again also takes the transaction's amount of now as
     * the amount the split was made for, which clears a review mark). The rows are checked by {@link SplitParts}; then every category must
     * exist, be active and fit the scope of the transaction's account, as for {@link #setHand}; a category that is archived, or of the other
     * scope after the account's scope changed (issue #358), but already in this transaction's split may stay, so an edit does not force a change the owner did not mean. The hand choice and the rule columns are not
     * touched: removing the split brings them back. Parts keep their id while their position stays. Refused with nothing stored when
     * anything is wrong. Nothing here logs an amount, a note or a category name.
     */
    public synchronized void setSplit(long transactionId, List<SplitParts.Row> rows) {
        record Target(String scope, String source, String status, long amountCents) {
        }
        Target target = jdbc.sql("select a.scope, a.source, t.status, t.amount_cents from transactions t join account a on a.id = t.account_id where t.id = ?")
                .param(transactionId)
                .query((rs, row) -> new Target(rs.getString("scope"), rs.getString("source"), rs.getString("status"), rs.getLong("amount_cents")))
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        // A transfer between own accounts has no category and so no split (issue #96).
        if (jdbc.sql("select is_transfer from transactions where id = ?").param(transactionId).query(Integer.class).single() == 1) {
            throw new CategoryException(CategoryException.Reason.TRANSFER, "transaction");
        }
        checkNotSettled(transactionId);
        List<SplitParts.Part> all = SplitParts.build(target.amountCents(), rows);
        List<SplitParts.Part> parts = all.stream().filter(p -> !p.isAdvance() && !p.isNoCategory()).toList();
        List<SplitParts.Part> advances = all.stream().filter(SplitParts.Part::isAdvance).toList();
        List<SplitParts.Part> nones = all.stream().filter(SplitParts.Part::isNoCategory).toList();
        Scope scope = Scope.parse(target.scope());
        List<Long> held = jdbc.sql("select category_id from transaction_split_part where transaction_id = ?").param(transactionId).query(Long.class).list();
        Map<Long, Category> byId = new HashMap<>();
        categories().forEach(c -> byId.put(c.id(), c));
        for (SplitParts.Part part : parts) {
            Category category = byId.get(part.categoryId());
            if (category == null) {
                throw new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category", 0, part.row());
            }
            if (category.archived() && !held.contains(category.id())) {
                throw new CategoryException(CategoryException.Reason.ARCHIVED, "category", 0, part.row());
            }
            if (!category.appliesTo(scope) && !held.contains(category.id())) {
                throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category", 0, part.row());
            }
        }
        // An advance only on money that went out, booked, of a private account that is not the bookkeeping one (issue #156): a pending row may be
        // replaced at booking, business spending is not the owner's own, and a bookkeeping expense is also income from the business (issue #296).
        if (!advances.isEmpty() && (target.amountCents() >= 0 || !"booked".equals(target.status()) || scope != Scope.PRIVATE
                || "bookkeeping".equals(target.source()))) {
            throw new CategoryException(CategoryException.Reason.ADVANCE_NOT_ALLOWED, "person", 0, advances.get(0).row());
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into transaction_split (transaction_id, amount_cents, set_at) values (?, ?, ?)
                            on conflict (transaction_id) do update set amount_cents = excluded.amount_cents, set_at = excluded.set_at
                            """)
                    .params(transactionId, target.amountCents(), now)
                    .update();
            // The first write holds the database's write lock, so the scope read here cannot change again before the commit (issue #501): if it is
            // not the one the parts were checked against, nothing is kept (the rollback undoes the write above).
            String scopeNow = jdbc.sql("select a.scope from transactions t join account a on a.id = t.account_id where t.id = ?").param(transactionId)
                    .query(String.class).optional().orElse(null);
            if (!target.scope().equals(scopeNow)) {
                throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
            }
            for (int i = 0; i < parts.size(); i++) {
                SplitParts.Part part = parts.get(i);
                int changed = jdbc.sql("update transaction_split_part set amount_cents = ?, category_id = ?, note = ? where transaction_id = ? and position = ?")
                        .params(part.amountCents(), part.categoryId(), part.note(), transactionId, i + 1)
                        .update();
                if (changed == 0) {
                    jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id, note) values (?, ?, ?, ?, ?)")
                            .params(transactionId, i + 1, part.amountCents(), part.categoryId(), part.note())
                            .update();
                }
            }
            jdbc.sql("delete from transaction_split_part where transaction_id = ? and position > ?").params(transactionId, parts.size()).update();
            // The advanced parts keep their own positions and ids the same way (issue #156).
            for (int i = 0; i < advances.size(); i++) {
                SplitParts.Part part = advances.get(i);
                int changed = jdbc.sql("update split_advance set amount_cents = ?, person = ?, note = ? where transaction_id = ? and position = ?")
                        .params(part.amountCents(), part.person(), part.note(), transactionId, i + 1)
                        .update();
                if (changed == 0) {
                    jdbc.sql("insert into split_advance (transaction_id, position, amount_cents, person, note) values (?, ?, ?, ?, ?)")
                            .params(transactionId, i + 1, part.amountCents(), part.person(), part.note())
                            .update();
                }
            }
            jdbc.sql("delete from split_advance where transaction_id = ? and position > ?").params(transactionId, advances.size()).update();
            // The parts without a category too (issue #258), by their own positions.
            for (int i = 0; i < nones.size(); i++) {
                SplitParts.Part part = nones.get(i);
                int changed = jdbc.sql("update split_no_category_part set amount_cents = ?, note = ? where transaction_id = ? and position = ?")
                        .params(part.amountCents(), part.note(), transactionId, i + 1)
                        .update();
                if (changed == 0) {
                    jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents, note) values (?, ?, ?, ?)")
                            .params(transactionId, i + 1, part.amountCents(), part.note())
                            .update();
                }
            }
            jdbc.sql("delete from split_no_category_part where transaction_id = ? and position > ?").params(transactionId, nones.size()).update();
        });
        LOG.info("Saved a split of {} parts", all.size());
    }

    /**
     * A transaction that pays an advance back has no split (it counts wholly as that repayment), and while an advance of the transaction has
     * a repayment linked its split cannot change, so a repayment never points at an advance that changed under it (issue #156).
     */
    private void checkNotSettled(long transactionId) {
        if (jdbc.sql("select count(*) from advance_settlement where transaction_id = ?").param(transactionId).query(Long.class).single() > 0) {
            throw new CategoryException(CategoryException.Reason.REPAYMENT, "transaction");
        }
        if (jdbc.sql("""
                select (select count(*) from advance_settlement s join split_advance a on a.id = s.advance_id where a.transaction_id = :id)
                     + (select count(*) from advance_writeoff w join split_advance a on a.id = w.advance_id where a.transaction_id = :id)
                """).param("id", transactionId).query(Long.class).single() > 0) {
            throw new CategoryException(CategoryException.Reason.ADVANCE_SETTLED, "transaction");
        }
    }

    /** Takes the split away: the transaction has the category it had before (the owner's choice, else what the rules gave it for its current fields, issue #271). */
    public synchronized void removeSplit(long transactionId) {
        long exists = jdbc.sql("select count(*) from transactions where id = ?").param(transactionId).query(Long.class).single();
        if (exists == 0) {
            throw new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction");
        }
        checkNotSettled(transactionId);
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("delete from transaction_split_part where transaction_id = ?").param(transactionId).update();
            jdbc.sql("delete from split_advance where transaction_id = ?").param(transactionId).update();
            jdbc.sql("delete from split_no_category_part where transaction_id = ?").param(transactionId).update();
            jdbc.sql("delete from transaction_split where transaction_id = ?").param(transactionId).update();
        });
        LOG.info("Removed a split");
    }

    /** Every category the owner chose by hand, by transaction (the CSV export, issue #214). */
    public List<StoredCategoryChoice> storedChoices() {
        return jdbc.sql("select transaction_id, category_id, set_at from transaction_category order by transaction_id")
                .query((rs, row) -> new StoredCategoryChoice(rs.getLong("transaction_id"), rs.getLong("category_id"),
                        Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** Every review-inbox "leave uncategorised" mark, by transaction (the CSV export, issue #214). */
    public List<StoredReviewSkip> storedSkips() {
        return jdbc.sql("select transaction_id, set_at from transaction_review_skip order by transaction_id")
                .query((rs, row) -> new StoredReviewSkip(rs.getLong("transaction_id"), Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** Every "no category" mark the owner set by hand, by transaction (the data export, issue #256). */
    public List<StoredNoCategoryMark> storedNoCategoryMarks() {
        return jdbc.sql("select transaction_id, set_at from transaction_no_category order by transaction_id")
                .query((rs, row) -> new StoredNoCategoryMark(rs.getLong("transaction_id"), Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** Every stored split with the amount it was made for, by transaction (the CSV export, issue #213). */
    public List<StoredSplit> storedSplits() {
        return jdbc.sql("select transaction_id, amount_cents, set_at from transaction_split order by transaction_id")
                .query((rs, row) -> new StoredSplit(rs.getLong("transaction_id"), Money.ofCents(rs.getLong("amount_cents")),
                        Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** Every stored split part, by transaction then position, the owner's order (the CSV export, issue #213). */
    public List<StoredSplitPart> storedSplitParts() {
        return jdbc.sql("select id, transaction_id, position, category_id, amount_cents, note from transaction_split_part "
                + "order by transaction_id, position")
                .query((rs, row) -> new StoredSplitPart(rs.getLong("id"), rs.getLong("transaction_id"), rs.getInt("position"),
                        rs.getLong("category_id"), Money.ofCents(rs.getLong("amount_cents")), rs.getString("note")))
                .list();
    }

    /** Every part without a category, by transaction then position, the owner's order (the CSV export, issue #258). */
    public List<StoredNoCategoryPart> storedNoCategoryParts() {
        return jdbc.sql("select id, transaction_id, position, amount_cents, note from split_no_category_part order by transaction_id, position")
                .query((rs, row) -> new StoredNoCategoryPart(rs.getLong("id"), rs.getLong("transaction_id"), rs.getInt("position"),
                        Money.ofCents(rs.getLong("amount_cents")), rs.getString("note")))
                .list();
    }

    /** Every advanced part, by transaction then position, the owner's order (the CSV export, issue #156). */
    public List<StoredAdvance> storedAdvances() {
        return jdbc.sql("""
                        select a.id, a.transaction_id, a.position, a.person, a.amount_cents, a.note, w.written_off_at, w.category_id, k.name as category_name
                        from split_advance a left join advance_writeoff w on w.advance_id = a.id left join category k on k.id = w.category_id
                        order by a.transaction_id, a.position
                        """)
                .query((rs, row) -> new StoredAdvance(rs.getLong("id"), rs.getLong("transaction_id"), rs.getInt("position"), rs.getString("person"),
                        Money.ofCents(rs.getLong("amount_cents")), rs.getString("note"),
                        rs.getString("written_off_at") == null ? null : Instant.parse(rs.getString("written_off_at")),
                        rs.getObject("category_id") == null ? null : rs.getLong("category_id"), rs.getString("category_name")))
                .list();
    }

    /** Every repayment linked to an advance, by advance then transaction (the CSV export, issue #156). */
    public List<StoredAdvanceSettlement> storedSettlements() {
        return jdbc.sql("select advance_id, transaction_id, amount_cents, set_at from advance_settlement order by advance_id, transaction_id")
                .query((rs, row) -> new StoredAdvanceSettlement(rs.getLong("advance_id"), rs.getLong("transaction_id"),
                        Money.ofCents(rs.getLong("amount_cents")), Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** The split of a transaction, with the parts in order; empty when it has none. */
    public Optional<Split> split(long transactionId) {
        record Header(long madeFor, long current) {
        }
        Optional<Header> header = jdbc.sql("""
                        select s.amount_cents as made, t.amount_cents as now_cents
                        from transaction_split s join transactions t on t.id = s.transaction_id where s.transaction_id = ?
                        """)
                .param(transactionId)
                .query((rs, row) -> new Header(rs.getLong("made"), rs.getLong("now_cents")))
                .optional();
        if (header.isEmpty()) {
            return Optional.empty();
        }
        List<Split.Part> parts = jdbc.sql("""
                        select p.id, p.position, p.amount_cents, p.category_id, c.name, c.archived, p.note
                        from transaction_split_part p join category c on c.id = p.category_id
                        where p.transaction_id = ? order by p.position
                        """)
                .param(transactionId)
                .query((rs, row) -> new Split.Part(rs.getLong("id"), rs.getInt("position"), rs.getLong("amount_cents"), rs.getLong("category_id"),
                        rs.getString("name"), rs.getInt("archived") == 1, rs.getString("note")))
                .list();
        List<Split.AdvancePart> advances = jdbc.sql("""
                        select id, position, amount_cents, person, note from split_advance where transaction_id = ? order by position
                        """)
                .param(transactionId)
                .query((rs, row) -> new Split.AdvancePart(rs.getLong("id"), rs.getInt("position"), rs.getLong("amount_cents"), rs.getString("person"),
                        rs.getString("note")))
                .list();
        List<Split.NoCategoryPart> nones = jdbc.sql("select id, position, amount_cents, note from split_no_category_part where transaction_id = ? order by position")
                .param(transactionId)
                .query((rs, row) -> new Split.NoCategoryPart(rs.getLong("id"), rs.getInt("position"), rs.getLong("amount_cents"), rs.getString("note")))
                .list();
        return Optional.of(new Split(transactionId, header.get().madeFor(), header.get().current(), parts, advances, nones));
    }

    /**
     * The splits of these transactions that have one, parts in order (four queries for a whole batch: the headers, the parts, the
     * advanced parts and the parts without a category; pass a batch's ids, not thousands). A transaction without a split is not in the result.
     */
    public Map<Long, Split> splits(Collection<Long> transactionIds) {
        Map<Long, Split> found = new HashMap<>();
        if (transactionIds.isEmpty()) {
            return found;
        }
        record Header(long madeFor, long current) {
        }
        Map<Long, Header> headers = new HashMap<>();
        jdbc.sql("""
                        select s.transaction_id, s.amount_cents as made, t.amount_cents as now_cents
                        from transaction_split s join transactions t on t.id = s.transaction_id where s.transaction_id in (:ids)
                        """)
                .param("ids", transactionIds)
                .query((RowCallbackHandler) rs -> headers.put(rs.getLong("transaction_id"),
                        new Header(rs.getLong("made"), rs.getLong("now_cents"))));
        if (headers.isEmpty()) {
            return found;
        }
        Map<Long, List<Split.Part>> parts = new HashMap<>();
        jdbc.sql("""
                        select p.transaction_id, p.id, p.position, p.amount_cents, p.category_id, c.name, c.archived, p.note
                        from transaction_split_part p join category c on c.id = p.category_id
                        where p.transaction_id in (:ids) order by p.transaction_id, p.position
                        """)
                .param("ids", headers.keySet())
                .query((RowCallbackHandler) rs -> parts
                        .computeIfAbsent(rs.getLong("transaction_id"), k -> new ArrayList<>())
                        .add(new Split.Part(rs.getLong("id"), rs.getInt("position"), rs.getLong("amount_cents"), rs.getLong("category_id"),
                                rs.getString("name"), rs.getInt("archived") == 1, rs.getString("note"))));
        Map<Long, List<Split.AdvancePart>> advances = new HashMap<>();
        jdbc.sql("""
                        select transaction_id, id, position, amount_cents, person, note from split_advance
                        where transaction_id in (:ids) order by transaction_id, position
                        """)
                .param("ids", headers.keySet())
                .query((RowCallbackHandler) rs -> advances
                        .computeIfAbsent(rs.getLong("transaction_id"), k -> new ArrayList<>())
                        .add(new Split.AdvancePart(rs.getLong("id"), rs.getInt("position"), rs.getLong("amount_cents"), rs.getString("person"),
                                rs.getString("note"))));
        Map<Long, List<Split.NoCategoryPart>> nones = new HashMap<>();
        jdbc.sql("""
                        select transaction_id, id, position, amount_cents, note from split_no_category_part
                        where transaction_id in (:ids) order by transaction_id, position
                        """)
                .param("ids", headers.keySet())
                .query((RowCallbackHandler) rs -> nones
                        .computeIfAbsent(rs.getLong("transaction_id"), k -> new ArrayList<>())
                        .add(new Split.NoCategoryPart(rs.getLong("id"), rs.getInt("position"), rs.getLong("amount_cents"), rs.getString("note"))));
        headers.forEach((id, h) -> found.put(id, new Split(id, h.madeFor(), h.current(), parts.getOrDefault(id, List.of()),
                advances.getOrDefault(id, List.of()), nones.getOrDefault(id, List.of()))));
        return found;
    }

    // ----- the review inbox (issue #92, docs/decisions/92-review-inbox.md)

    /**
     * Leaves a transaction out of the review inbox without giving it a category. Only a booked transaction without any category can be left out:
     * a pending one may vanish and one with a category is not in the inbox. The mark stops no rule; {@link #setHand} removes it.
     */
    public synchronized void skip(long transactionId) {
        record State(String status, boolean hand, boolean rule) {
        }
        State state = jdbc.sql("""
                        select t.status, exists (select 1 from transaction_category h where h.transaction_id = t.id)
                                   or exists (select 1 from transaction_no_category m where m.transaction_id = t.id) as hand,
                               t.rule_category_id is not null or exists (select 1 from transaction_split sp where sp.transaction_id = t.id) as rule
                        from transactions t where t.id = ?
                        """)
                .param(transactionId)
                .query((rs, row) -> new State(rs.getString("status"), rs.getInt("hand") == 1, rs.getInt("rule") == 1))
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        if (!"booked".equals(state.status()) || state.hand() || state.rule()) {
            throw new CategoryException(CategoryException.Reason.NOT_SKIPPABLE, "transaction");
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> jdbc.sql("""
                        insert into transaction_review_skip (transaction_id, set_at) values (?, ?)
                        on conflict (transaction_id) do nothing
                        """)
                .params(transactionId, now)
                .update());
    }

    /** Puts a transaction back in the review inbox (when it still has no category). Nothing happens if it was not left out. */
    public synchronized void unskip(long transactionId) {
        long exists = jdbc.sql("select count(*) from transactions where id = ?").param(transactionId).query(Long.class).single();
        if (exists == 0) {
            throw new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction");
        }
        inTransaction.executeWithoutResult(status ->
                jdbc.sql("delete from transaction_review_skip where transaction_id = ?").param(transactionId).update());
    }

    /** Whether the owner left this transaction out of the review inbox. */
    public boolean skipped(long transactionId) {
        return jdbc.sql("select count(*) from transaction_review_skip where transaction_id = ?").param(transactionId).query(Long.class).single() > 0;
    }

    /**
     * The review-inbox rows of one counterparty (issue #147, docs/decisions/147-categorise-several.md).
     *
     * @param scope the scope of the source's account: every row is on an account of this scope
     * @param counterparty the counterparty as the source shows it
     * @param ids the newest {@link TransactionService#PAGE_SIZE} rows, in inbox order ({@code booking_date desc, id desc}), the source included
     * @param more whether there are more rows of this counterparty than {@code ids} holds
     */
    public record CounterpartyGroup(Scope scope, String counterparty, List<Long> ids, boolean more) {
    }

    private record Source(long id, String scope, String counterparty, boolean transfer, boolean inInbox) {
    }

    /** One transaction's counterparty, scope and transfer flag, whether or not it is in the inbox. */
    private Optional<Source> source(long transactionId) {
        return jdbc.sql("select t.id, a.scope, " + SHOWN_COUNTERPARTY + " as counterparty, t.is_transfer, case when (" + TransactionService.INBOX_LISTED_WHERE + ") then 1 else 0 end as inbox "
                        + "from transactions t join account a on a.id = t.account_id where t.id = ?")
                .param(transactionId)
                .query((rs, row) -> new Source(rs.getLong("id"), rs.getString("scope"), rs.getString("counterparty"), rs.getInt("is_transfer") == 1,
                        rs.getInt("inbox") == 1))
                .optional();
    }

    /**
     * For each of the given inbox rows, how many inbox rows its counterparty has on its scope: what {@link #inboxOfCounterparty} would find, before
     * its page limit (issue #263). Two statements however many ids and however long the inbox: the shown rows, and one aggregate over the
     * listed inbox grouped by scope and shown counterparty; the names are folded in Java ({@link RuleMatcher#fold}, which SQL cannot do) and
     * summed. Transfers between own accounts are not counted, as in the group. An id that is unknown, not in the inbox or without a counterparty
     * is not in the result. Reads only, outside any write transaction; logs nothing.
     */
    public Map<Long, Long> inboxCountsOfCounterparty(Collection<Long> inboxIds) {
        Map<Long, Long> result = new HashMap<>();
        if (inboxIds == null || inboxIds.isEmpty()) {
            return result;
        }
        record Shown(long id, String scope, String counterparty) {
        }
        List<Long> ids = inboxIds.stream().distinct().toList();
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Shown> shown = jdbc.sql("select t.id, a.scope, " + SHOWN_COUNTERPARTY + " as counterparty from transactions t join account a on a.id = t.account_id "
                        + "where t.id in (" + marks + ") and " + TransactionService.INBOX_LISTED_WHERE)
                .params(new ArrayList<Object>(ids))
                .query((rs, i) -> new Shown(rs.getLong("id"), rs.getString("scope"), rs.getString("counterparty")))
                .list();
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("select a.scope, " + SHOWN_COUNTERPARTY + " as counterparty, count(*) as n from transactions t join account a on a.id = t.account_id "
                        + "where t.is_transfer = 0 and " + TransactionService.INBOX_LISTED_WHERE + " group by a.scope, counterparty")
                .query((rs, i) -> {
                    String folded = RuleMatcher.fold(rs.getString("counterparty"));
                    if (!folded.isEmpty()) {
                        counts.merge(rs.getString("scope") + "\u0000" + folded, rs.getLong("n"), Long::sum);
                    }
                    return null;
                }).list();
        for (Shown row : shown) {
            String folded = RuleMatcher.fold(row.counterparty());
            if (!folded.isEmpty()) {
                result.put(row.id(), counts.getOrDefault(row.scope() + "\u0000" + folded, 0L));
            }
        }
        return result;
    }

    /**
     * The review-inbox rows that have the same counterparty (equal after {@link RuleMatcher#fold}, never empty) and the same account scope as
     * this one, the rows the owner can give one category in one step. Empty when the transaction is not in the inbox or has no counterparty.
     * A transfer between own accounts is left out: it has no category (issue #96). Read in batches outside any write transaction; writes nothing.
     */
    public Optional<CounterpartyGroup> inboxOfCounterparty(long sourceId) {
        Optional<Source> found = source(sourceId).filter(Source::inInbox);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        String own = RuleMatcher.fold(found.get().counterparty());
        if (own.isEmpty()) {
            return Optional.empty();
        }
        record Member(long id, LocalDate date) {
        }
        List<Member> members = new ArrayList<>();
        long after = 0;
        while (true) {
            List<Member> batch = new ArrayList<>();
            List<String> shown = new ArrayList<>();
            jdbc.sql("select t.id, t.booking_date, " + SHOWN_COUNTERPARTY + " as counterparty from transactions t join account a on a.id = t.account_id "
                            + "where t.id > ? and a.scope = ? and t.is_transfer = 0 and " + TransactionService.INBOX_LISTED_WHERE + " order by t.id limit ?")
                    .params(after, found.get().scope(), batchSize)
                    .query((RowCallbackHandler) rs -> {
                        batch.add(new Member(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date"))));
                        shown.add(rs.getString("counterparty"));
                    });
            if (batch.isEmpty()) {
                break;
            }
            for (int i = 0; i < batch.size(); i++) {
                if (RuleMatcher.fold(shown.get(i)).equals(own)) {
                    members.add(batch.get(i));
                }
            }
            after = batch.getLast().id();
        }
        members.sort((a, b) -> a.date().equals(b.date()) ? Long.compare(b.id(), a.id()) : b.date().compareTo(a.date()));
        int limit = TransactionService.PAGE_SIZE;
        List<Long> ids = members.stream().limit(limit).map(Member::id).toList();
        return Optional.of(new CounterpartyGroup(Scope.parse(found.get().scope()), found.get().counterparty().strip(), ids, members.size() > limit));
    }

    /**
     * Gives several review-inbox rows of one counterparty the same category by hand, in one step and without a rule (issue #147). {@code sourceId}
     * names the group ({@link #inboxOfCounterparty}); the category is checked as {@link #setHand} checks it against the group's scope. All is checked
     * before anything is written, and one refusal stores nothing: no id or more than {@link TransactionService#PAGE_SIZE}
     * ({@code NOTHING_CHOSEN}, {@code TOO_MANY_CHOSEN}), an unknown id ({@code NOT_FOUND}), a transfer ({@code TRANSFER}) or a row of another
     * counterparty or scope ({@code NOT_SAME_COUNTERPARTY}). A row that left the inbox since it was shown (the owner set it elsewhere, split it, a rule
     * gave it a category) is left alone and not counted (hard rule 10). Returns how many rows were set. No rule is added or run.
     */
    public synchronized int setHandForCounterparty(long sourceId, Collection<Long> ids, long categoryId) {
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(categoryId)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        List<Long> chosen = chosenOfGroup(sourceId, ids, category);
        String now = Instant.now(clock).toString();
        Integer set = inTransaction.execute(status -> {
            int count = 0;
            for (long id : chosen) {
                // Only a row still in the inbox that is not a transfer by now (recognition does not take this lock): it has no hand choice, no "no category" mark and no skip mark, so there is nothing to replace or delete.
                count += jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) select t.id, ?, ? from transactions t where t.id = ? and t.is_transfer = 0 and "
                                + TransactionService.INBOX_LISTED_WHERE + FITS_SCOPE_NOW)
                        .params(categoryId, now, id, scopeCode(category), scopeCode(category))
                        .update();
            }
            return count;
        });
        int done = set == null ? 0 : set;
        LOG.info("Set a category by hand on {} transactions of one counterparty", done);
        fileFamiliarAfterChoice();
        return done;
    }

    /**
     * The checks every write over several rows of one counterparty makes before it writes (issues #147, #261): the group of {@code sourceId}, then
     * {@code category} (when not null) against the group's scope, then the ids. Returns the distinct ids; throws and writes nothing otherwise.
     */
    private List<Long> chosenOfGroup(long sourceId, Collection<Long> ids, Category category) {
        Source group = source(sourceId).filter(Source::inInbox).orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        String own = RuleMatcher.fold(group.counterparty());
        if (own.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction");
        }
        if (category != null && !category.appliesTo(Scope.parse(group.scope()))) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
        }
        List<Long> chosen = ids == null ? List.of() : ids.stream().distinct().toList();
        if (chosen.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NOTHING_CHOSEN, "transactions");
        }
        if (chosen.size() > TransactionService.PAGE_SIZE) {
            throw new CategoryException(CategoryException.Reason.TOO_MANY_CHOSEN, "transactions");
        }
        for (long id : chosen) {
            Source row = source(id).orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
            if (row.transfer()) {
                throw new CategoryException(CategoryException.Reason.TRANSFER, "transaction");
            }
            if (!group.scope().equals(row.scope()) || !own.equals(RuleMatcher.fold(row.counterparty()))) {
                throw new CategoryException(CategoryException.Reason.NOT_SAME_COUNTERPARTY, "transaction");
            }
        }
        return chosen;
    }

    /**
     * Leaves several review-inbox rows of one counterparty out of the inbox in one step (issue #261): the skip mark of {@link #skip}, no category,
     * no rule. Checked as {@link #setHandForCounterparty} is (without a category) and all or nothing. A row that left the inbox since it was shown
     * is left alone and not counted (hard rule 10). Returns how many rows were marked.
     */
    public synchronized int skipForCounterparty(long sourceId, Collection<Long> ids) {
        List<Long> chosen = chosenOfGroup(sourceId, ids, null);
        String now = Instant.now(clock).toString();
        Integer marked = inTransaction.execute(status -> {
            int count = 0;
            for (long id : chosen) {
                count += jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) select t.id, ? from transactions t where t.id = ? and t.is_transfer = 0 and "
                                + TransactionService.INBOX_LISTED_WHERE + " on conflict (transaction_id) do nothing")
                        .params(now, id)
                        .update();
            }
            return count;
        });
        int done = marked == null ? 0 : marked;
        LOG.info("Left {} transactions of one counterparty uncategorised", done);
        return done;
    }

    /**
     * Gives the ticked rows of the transactions page the same category by hand, in one step and without a rule (issue #262). Unlike
     * {@link #setHandForCounterparty} the rows need not be in the review inbox or of one counterparty: a row that has a rule category or an earlier
     * hand choice gets this one, as {@link #setHand} does for one row. All is checked before anything is written and one refusal stores nothing:
     * no id or more than {@link TransactionService#PAGE_SIZE} ({@code NOTHING_CHOSEN}, {@code TOO_MANY_CHOSEN}), an unknown category or id, an
     * archived category, a transfer between own accounts ({@code TRANSFER}) or a row whose account scope the category does not fit
     * ({@code SCOPE_CONFLICT}). Returns how many rows were set. No rule is added or run. Not {@link #setHandForRows}, which only fills rows still
     * in the review inbox and never replaces a choice.
     */
    public synchronized int setHandForTransactions(Collection<Long> ids, long categoryId) {
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(categoryId)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        List<Long> chosen = ids == null ? List.of() : ids.stream().distinct().toList();
        if (chosen.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NOTHING_CHOSEN, "transactions");
        }
        if (chosen.size() > TransactionService.PAGE_SIZE) {
            throw new CategoryException(CategoryException.Reason.TOO_MANY_CHOSEN, "transactions");
        }
        for (long id : chosen) {
            var row = jdbc.sql("select a.scope, t.is_transfer from transactions t join account a on a.id = t.account_id where t.id = ?")
                    .param(id)
                    .query((rs, n) -> Map.entry(rs.getString("scope"), rs.getInt("is_transfer") == 1))
                    .optional()
                    .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
            if (row.getValue()) {
                throw new CategoryException(CategoryException.Reason.TRANSFER, "transaction");
            }
            if (!category.appliesTo(Scope.parse(row.getKey()))) {
                throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
            }
        }
        String now = Instant.now(clock).toString();
        String code = scopeCode(category);
        inTransaction.executeWithoutResult(status -> {
            for (long id : chosen) {
                // The three writes of setHand, for each row: the choice, no skip mark and no "no category" mark. The scope of the row's account is
                // bound in the statement (issue #501): a scope change that committed after the check above refuses the whole step, nothing is stored.
                int written = jdbc.sql("""
                                insert into transaction_category (transaction_id, category_id, set_at)
                                select t.id, ?, ? from transactions t where t.id = ? and t.is_transfer = 0""" + FITS_SCOPE_NOW + """

                                on conflict (transaction_id) do update set category_id = excluded.category_id, set_at = excluded.set_at
                                """)
                        .params(categoryId, now, id, code, code)
                        .update();
                if (written == 0) {
                    boolean exists = jdbc.sql("select count(*) from transactions where id = ?").param(id).query(Long.class).single() > 0;
                    boolean transfer = exists && jdbc.sql("select is_transfer from transactions where id = ?").param(id).query(Integer.class).single() == 1;
                    throw new CategoryException(!exists ? CategoryException.Reason.NOT_FOUND : transfer ? CategoryException.Reason.TRANSFER : CategoryException.Reason.SCOPE_CONFLICT,
                            !exists ? "transaction" : transfer ? "transaction" : "category");
                }
                jdbc.sql("delete from transaction_review_skip where transaction_id = ?").param(id).update();
                jdbc.sql("delete from transaction_no_category where transaction_id = ?").param(id).update();
            }
        });
        LOG.info("Set a category by hand on {} transactions chosen on the transactions page", chosen.size());
        fileFamiliarAfterChoice();
        return chosen.size();
    }

    // ----- the history clean-up (issue #311, docs/decisions/311-history-clean-up.md)

    /** How the groups of old rows are ordered: by how many rows they hold, or by how much money they cover (the sum of absolute amounts). */
    public enum OlderSort {
        COUNT, AMOUNT;

        /** The sort of a query value; anything unknown is {@link #COUNT}. */
        public static OlderSort parse(String value) {
            return "amount".equals(value) ? AMOUNT : COUNT;
        }

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One counterparty of old uncategorised rows within one scope.
     *
     * @param key the group key as the writes read it: the shown counterparty, trimmed and lower-cased
     * @param name the counterparty as its newest row shows it
     * @param newestId the newest row (highest id) of the group: the suggestion and the rule offer are made from it
     * @param sumCents the signed sum, integer cents
     */
    public record OlderGroup(Scope scope, String key, String name, long newestId, long count, long sumCents, LocalDate first, LocalDate last) {
    }

    /** One page of groups; {@code page} counts from 0. */
    public record OlderGroups(List<OlderGroup> groups, int page, boolean more) {
    }

    /**
     * How far the clean-up is.
     *
     * @param total the old rows a clean-up is about: booked, still reported, not a transfer, booked before the inbox start date
     * @param categorised those with a category (by hand, a split or a rule)
     * @param left those without one that the owner left uncategorised or marked "no category"
     */
    public record OlderProgress(long total, long categorised, long left) {
    }

    /** What setting a category on a group did: how many rows, and the newest of them (0 when none). */
    public record OlderSet(int count, long newestId) {
    }

    /** The group key of a row on the alias {@code t}: the shown counterparty, trimmed and lower-cased, empty when it has none. */
    private static final String OLDER_KEY = "lower(trim(coalesce(" + TransactionService.SHOWN_NOW + ", '')))";

    /** The rows of the clean-up: old, uncategorised, not a transfer (it has no category, issue #96), on the alias {@code t} joined with {@code a}. */
    private static final String OLDER_ROWS = TransactionService.OLDER_UNCATEGORISED_WHERE;

    /**
     * The old uncategorised rows grouped by counterparty within a scope, one query, {@link TransactionService#PAGE_SIZE} groups a page
     * ({@code page} counts from 0). Biggest first: by count, or by the sum of absolute amounts, ties broken the same way every time so paging is
     * stable. A row without a counterparty is in no group ({@link #olderWithoutCounterparty()}). Writes nothing.
     */
    public OlderGroups olderGroups(OlderSort sort, int page) {
        int number = Math.max(0, page);
        String order = sort == OlderSort.AMOUNT ? "absolute desc, n desc" : "n desc, absolute desc";
        List<OlderGroup> rows = jdbc.sql("select a.scope as scope, " + OLDER_KEY + " as k, count(*) as n, sum(t.amount_cents) as total, sum(abs(t.amount_cents)) as absolute, "
                        + "min(t.booking_date) as first_date, max(t.booking_date) as last_date, max(t.id) as newest "
                        + "from transactions t join account a on a.id = t.account_id where " + OLDER_ROWS + " and " + OLDER_KEY + " <> '' "
                        + "group by a.scope, k order by " + order + ", k, a.scope limit ? offset ?")
                .params(TransactionService.PAGE_SIZE + 1, (long) number * TransactionService.PAGE_SIZE)
                .query((rs, i) -> new OlderGroup(Scope.parse(rs.getString("scope")), rs.getString("k"), "", rs.getLong("newest"), rs.getLong("n"),
                        rs.getLong("total"), LocalDate.parse(rs.getString("first_date")), LocalDate.parse(rs.getString("last_date"))))
                .list();
        boolean more = rows.size() > TransactionService.PAGE_SIZE;
        List<OlderGroup> shown = more ? rows.subList(0, TransactionService.PAGE_SIZE) : rows;
        if (shown.isEmpty()) {
            return new OlderGroups(List.of(), number, false);
        }
        Map<Long, String> names = new HashMap<>();
        jdbc.sql("select t.id, " + SHOWN_COUNTERPARTY + " as counterparty from transactions t where t.id in (:ids)")
                .param("ids", shown.stream().map(OlderGroup::newestId).toList())
                .query((RowCallbackHandler) rs -> names.put(rs.getLong("id"), rs.getString("counterparty")));
        List<OlderGroup> named = shown.stream()
                .map(g -> new OlderGroup(g.scope(), g.key(), names.getOrDefault(g.newestId(), g.key()).strip(), g.newestId(), g.count(), g.sumCents(), g.first(), g.last()))
                .toList();
        return new OlderGroups(named, number, more);
    }

    /** How many old uncategorised rows have no counterparty, so the page cannot group them. */
    public long olderWithoutCounterparty() {
        return jdbc.sql("select count(*) from transactions t where " + OLDER_ROWS + " and " + OLDER_KEY + " = ''").query(Long.class).single();
    }

    /** The progress of the clean-up, from one query over the old rows ({@link OlderProgress}). */
    public OlderProgress olderProgress() {
        return jdbc.sql("""
                        select count(*) as total,
                               coalesce(sum(case when c.cat = 1 then 1 else 0 end), 0) as categorised,
                               coalesce(sum(case when c.cat = 0 and c.parked = 1 then 1 else 0 end), 0) as parked
                        from (select case when exists (select 1 from transaction_category h where h.transaction_id = t.id)
                                            or exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                                            or (t.rule_category_id is not null and not exists (select 1 from transaction_no_category m where m.transaction_id = t.id))
                                          then 1 else 0 end as cat,
                                     case when exists (select 1 from transaction_review_skip s where s.transaction_id = t.id)
                                            or exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
                                          then 1 else 0 end as parked
                              from transactions t
                              where t.status = 'booked' and t.no_longer_reported_at is null and t.is_transfer = 0
                                and t.booking_date < (select start_date from review_inbox_start where id = 1)) c
                        """)
                .query((rs, i) -> new OlderProgress(rs.getLong("total"), rs.getLong("categorised"), rs.getLong("parked")))
                .single();
    }

    /**
     * Gives every old uncategorised row of one group (a scope and a group key, as {@link #olderGroups} shows them) the same category by hand,
     * without a rule. The category is checked as {@link #setHand} checks it ({@code UNKNOWN_CATEGORY}, {@code ARCHIVED}, {@code SCOPE_CONFLICT}
     * against the group's scope); a blank key is {@code NOT_FOUND}. A row that has a category, a split, a rule category or a mark, a transfer and a
     * row booked on or after the start date are not in the where and so are never touched (hard rule 10). Returns how many rows were set and the
     * newest of them; 0 when the group was already dealt with. Logs the count only.
     */
    public synchronized OlderSet setHandForOlderGroup(Scope scope, String key, long categoryId) {
        return setHandForOlderGroup(scope, key, categoryId, Instant.now(clock));
    }

    /** As above, with the time every row of the write stores as {@code set_at}: the page carries it to the undo (issue #419). */
    public synchronized OlderSet setHandForOlderGroup(Scope scope, String key, long categoryId, Instant at) {
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(categoryId)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        if (key == null || key.isBlank()) {
            throw new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction");
        }
        if (!category.appliesTo(scope)) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
        }
        String now = at.toString();
        String where = " from transactions t join account a on a.id = t.account_id where a.scope = ? and " + OLDER_KEY + " = ? and " + OLDER_ROWS;
        OlderSet done = inTransaction.execute(status -> {
            Long newest = jdbc.sql("select max(t.id)" + where).params(scope.code(), key).query(Long.class).optional().orElse(null);
            if (newest == null) {
                return new OlderSet(0, 0);
            }
            int count = insertOlderGroup(scope, key, categoryId, now);
            return new OlderSet(count, count == 0 ? 0 : newest);
        });
        OlderSet result = done == null ? new OlderSet(0, 0) : done;
        LOG.info("Set a category by hand on {} old transactions of one counterparty", result.count());
        return result;
    }

    /** The one statement every group write uses: the old-row where of the group, never a list of ids from the page (docs/gotchas.md, #311). */
    private int insertOlderGroup(Scope scope, String key, long categoryId, String now) {
        return jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) select t.id, ?, ? from transactions t join account a on a.id = t.account_id "
                        + "where a.scope = ? and " + OLDER_KEY + " = ? and " + OLDER_ROWS)
                .params(categoryId, now, scope.code(), key)
                .update();
    }

    /** One group of the clean-up as the page posts it: its scope and its key. */
    public record OlderRef(Scope scope, String key) {
    }

    /**
     * Gives every old uncategorised row of several groups the same category by hand, without a rule (issue #418). All is checked before anything is
     * written and one refusal stores nothing: the category ({@code UNKNOWN_CATEGORY}, {@code ARCHIVED}), no group ({@code NOTHING_CHOSEN}), more than
     * {@link TransactionService#PAGE_SIZE} groups ({@code TOO_MANY_CHOSEN}), a blank key ({@code NOT_FOUND}), a category that does not fit the scope
     * of one chosen group ({@code SCOPE_CONFLICT}). Each group is then written as {@link #setHandForOlderGroup} writes one; a group that was dealt with
     * in the meantime adds nothing. Returns how many rows were set; logs the count only.
     */
    public synchronized int setHandForOlderGroups(List<OlderRef> groups, long categoryId) {
        return setHandForOlderGroups(groups, categoryId, Instant.now(clock));
    }

    /** As above, with the time every row of the write stores as {@code set_at} (issue #419). */
    public synchronized int setHandForOlderGroups(List<OlderRef> groups, long categoryId, Instant at) {
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(categoryId)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        List<OlderRef> chosen = groups == null ? List.of() : groups.stream().distinct().toList();
        if (chosen.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NOTHING_CHOSEN, "groups");
        }
        if (chosen.size() > TransactionService.PAGE_SIZE) {
            throw new CategoryException(CategoryException.Reason.TOO_MANY_CHOSEN, "groups");
        }
        for (OlderRef group : chosen) {
            if (group.key() == null || group.key().isBlank()) {
                throw new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction");
            }
            if (!category.appliesTo(group.scope())) {
                throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
            }
        }
        String now = at.toString();
        Integer total = inTransaction.execute(status -> {
            int count = 0;
            for (OlderRef group : chosen) {
                count += insertOlderGroup(group.scope(), group.key(), categoryId, now);
            }
            return count;
        });
        int done = total == null ? 0 : total;
        LOG.info("Set a category by hand on {} old transactions of {} counterparties", done, chosen.size());
        return done;
    }

    /**
     * The old rows of one group, found by any row of it: its scope, its key, the counterparty as that row shows it, and the ids of the rows still
     * in the clean-up, newest first, at most {@link TransactionService#PAGE_SIZE}.
     *
     * @param more there are rows beyond those listed
     */
    public record OlderRows(Scope scope, String key, String name, List<Long> ids, boolean more) {
    }

    /** Empty when the row is unknown or has no counterparty (it is in no group). Reads only. */
    public Optional<OlderRows> olderGroupRows(long sourceId) {
        record Found(String scope, String key, String name) {
        }
        Optional<Found> found = jdbc.sql("select a.scope, " + OLDER_KEY + " as k, " + SHOWN_COUNTERPARTY + " as n from transactions t join account a on a.id = t.account_id where t.id = ?")
                .param(sourceId)
                .query((rs, i) -> new Found(rs.getString("scope"), rs.getString("k"), rs.getString("n")))
                .optional()
                .filter(f -> !f.key().isEmpty());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Scope scope = Scope.parse(found.get().scope());
        List<Long> ids = jdbc.sql("select t.id from transactions t join account a on a.id = t.account_id where a.scope = ? and " + OLDER_KEY + " = ? and " + OLDER_ROWS
                        + " order by t.booking_date desc, t.id desc limit ?")
                .params(scope.code(), found.get().key(), TransactionService.PAGE_SIZE + 1)
                .query(Long.class)
                .list();
        boolean more = ids.size() > TransactionService.PAGE_SIZE;
        return Optional.of(new OlderRows(scope, found.get().key(), found.get().name().strip(), more ? ids.subList(0, TransactionService.PAGE_SIZE) : ids, more));
    }

    /**
     * Gives the ticked old rows of one group a category by hand, without a rule (issue #418). The group is the one of {@code sourceId}; the category
     * is checked as {@link #setHandForOlderGroup} checks it against the group's scope. The posted ids can only narrow the old-row where of the
     * group, never widen it: an id that is unknown, of another group, a transfer, booked on or after the start date or already dealt with is not
     * written and not counted (hard rule 10). Returns how many rows were set.
     */
    public synchronized int setHandForOlderRows(long sourceId, Collection<Long> ids, long categoryId) {
        return setHandForOlderRows(sourceId, ids, categoryId, Instant.now(clock));
    }

    /** As above, with the time every row of the write stores as {@code set_at} (issue #419). */
    public synchronized int setHandForOlderRows(long sourceId, Collection<Long> ids, long categoryId, Instant at) {
        Category category = jdbc.sql("select id, name, scope, archived from category where id = ?")
                .param(categoryId)
                .query(CategoryService::category)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category"));
        if (category.archived()) {
            throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
        }
        OlderRows group = olderGroupRows(sourceId).orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        if (!category.appliesTo(group.scope())) {
            throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
        }
        List<Long> chosen = ids == null ? List.of() : ids.stream().distinct().toList();
        if (chosen.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NOTHING_CHOSEN, "transactions");
        }
        if (chosen.size() > TransactionService.PAGE_SIZE) {
            throw new CategoryException(CategoryException.Reason.TOO_MANY_CHOSEN, "transactions");
        }
        String now = at.toString();
        String marks = String.join(",", Collections.nCopies(chosen.size(), "?"));
        List<Object> params = new ArrayList<>(List.of(categoryId, now));
        params.addAll(chosen);
        params.add(group.scope().code());
        params.add(group.key());
        Integer set = inTransaction.execute(status -> jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) select t.id, ?, ? from transactions t "
                        + "join account a on a.id = t.account_id where t.id in (" + marks + ") and a.scope = ? and " + OLDER_KEY + " = ? and " + OLDER_ROWS)
                .params(params)
                .update());
        int done = set == null ? 0 : set;
        LOG.info("Set a category by hand on {} ticked old transactions of one counterparty", done);
        return done;
    }

    /**
     * Leaves every old uncategorised row of one group out of the lists: the skip mark of the inbox's "leave uncategorised" ({@link #skip}), which
     * each row can undo on its own page. Only the rows of {@link #olderGroups} for this scope and key are marked. Returns how many.
     */
    public synchronized int leaveOlderGroup(Scope scope, String key) {
        return leaveOlderGroup(scope, key, Instant.now(clock));
    }

    /** As above, with the time every mark of the write stores as {@code set_at} (issue #419). */
    public synchronized int leaveOlderGroup(Scope scope, String key, Instant at) {
        if (key == null || key.isBlank()) {
            throw new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction");
        }
        String now = at.toString();
        Integer count = inTransaction.execute(status -> jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) select t.id, ? "
                        + "from transactions t join account a on a.id = t.account_id where a.scope = ? and " + OLDER_KEY + " = ? and " + OLDER_ROWS
                        + " on conflict (transaction_id) do nothing")
                .params(now, scope.code(), key)
                .update());
        int done = count == null ? 0 : count;
        LOG.info("Left {} old transactions of one counterparty uncategorised", done);
        return done;
    }

    /** The time of a write that is about to be made, so the page can carry it to the undo (issue #419). */
    public Instant writeTime() {
        return Instant.now(clock);
    }

    /**
     * The rows an undo may touch although their mark carries the time of the write: a row the owner changed since is left alone. It has become a
     * transfer, been split, been marked "no category" or become a repayment of an advance (issue #419).
     */
    private static final String UNDO_UNCHANGED = " and not exists (select 1 from transactions t where t.id = %s.transaction_id and t.is_transfer = 1)"
            + " and not exists (select 1 from transaction_split sp where sp.transaction_id = %<s.transaction_id)"
            + " and not exists (select 1 from transaction_no_category m where m.transaction_id = %<s.transaction_id)"
            + " and not exists (select 1 from advance_settlement r where r.transaction_id = %<s.transaction_id)";

    /**
     * Undoes a history clean-up write of "set a category" (issue #419, docs/decisions/419-history-cleanup-undo.md): removes the hand choices that
     * hold this category and were stored with exactly this time, the time every row of one write shares. A row the owner changed since (another
     * category or the same one set again, which stores a new time; a split; "no category"; a transfer; a repayment) is not touched (hard rule 10).
     * Returns how many choices were removed; logs the count only.
     */
    public synchronized int undoOlderSet(Instant at, long categoryId) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from transaction_category where set_at = ? and category_id = ?"
                        + UNDO_UNCHANGED.formatted("transaction_category"))
                .params(at.toString(), categoryId)
                .update());
        LOG.info("Undid a category set by hand on {} old transactions", removed);
        return removed;
    }

    /**
     * Undoes a history clean-up write of "leave uncategorised": removes the skip marks stored with exactly this time, so the rows are old
     * uncategorised rows again. A row that was changed since (a category, a split, "no category", a transfer, a repayment) is not touched.
     * Returns how many marks were removed; logs the count only.
     */
    public synchronized int undoOlderLeave(Instant at) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from transaction_review_skip where set_at = ?"
                        + UNDO_UNCHANGED.formatted("transaction_review_skip")
                        + " and not exists (select 1 from transaction_category h where h.transaction_id = transaction_review_skip.transaction_id)")
                .params(at.toString())
                .update());
        LOG.info("Undid leaving {} old transactions uncategorised", removed);
        return removed;
    }

    // ----- suggestions (issue #310, docs/decisions/310-inbox-suggestions.md)

    /**
     * The category of a booked row as a suggestion reads it, on the alias {@code t}: the largest part of a split (ties go to the lowest position),
     * else the hand choice, else the rule's category unless the owner marked the row "no category". Null when the row has none.
     */
    private static final String SUGGESTION_CATEGORY = """
            coalesce((select p.category_id from transaction_split_part p where p.transaction_id = t.id order by abs(p.amount_cents) desc, p.position limit 1),
                     (select h.category_id from transaction_category h where h.transaction_id = t.id),
                     case when exists (select 1 from transaction_no_category m where m.transaction_id = t.id) then null else t.rule_category_id end)""";

    /** How far back a suggestion looks, counted from the oldest booking date of the page: a yearly payment keeps two earlier rows. */
    static final int SUGGESTION_HISTORY_YEARS = 2;

    /** The shop type a bank sent with a payment (a merchant category code), read from its stored record; null when there is none. */
    private static final String SHOP_TYPE = "case when t.source = 'bank' and json_valid(t.raw) then json_extract(t.raw, '$.merchant_category_code') end";

    private static final String TO_ACCOUNT = "coalesce(t.clean_counterparty_iban, t.counterparty_iban, '') <> ''";

    private static String suggestionKey(String scope, String counterparty) {
        String folded = counterparty == null ? "" : RuleMatcher.fold(counterparty);
        return folded.isEmpty() ? null : scope + "|" + folded;
    }

    /**
     * What to suggest for each of these review-inbox rows: the category the newest earlier row of the same counterparty (equal after
     * {@link RuleMatcher#fold}, never empty) on an account of the same scope has, see {@link Suggestions}. A row that has no suggestion is not in
     * the result: a transfer between own accounts, a counterparty with no usable categorised row whose kind of shop is not known either. For money
     * out to a counterparty without history, {@link ShopKinds} says what kind of shop it looks like, and the category is the one the owner gives
     * that kind, else the one named like it (docs/decisions/suggest-new-shops.md). History is every
     * booked row still reported and booked on or after {@link #SUGGESTION_HISTORY_YEARS} years before the oldest booking date of the page rows that
     * have a counterparty; a category that is archived, or does not fit the scope, is passed over. Read in batches of newest first (each row's
     * category worked out once, rows without one skipped), outside any write transaction, until every counterparty of the page has two usable rows
     * or the window runs out (docs/decisions/423-suggestion-scan.md). Writes nothing (hard rule 10: a suggestion is not an entry).
     */
    public Map<Long, Suggestions.Suggestion> suggestions(Collection<Long> inboxIds) {
        Map<Long, Suggestions.Suggestion> result = new HashMap<>();
        if (inboxIds.isEmpty()) {
            return result;
        }
        Map<Long, String> keyOfRow = new HashMap<>();
        Map<String, Scope> scopeOfKey = new HashMap<>();
        LocalDate[] oldest = new LocalDate[1];
        record Guessed(Scope scope, ShopKinds.Guess guess) {
        }
        Map<Long, Guessed> guesses = new HashMap<>();
        jdbc.sql("select t.id, t.booking_date, a.scope, " + SHOWN_COUNTERPARTY + " as counterparty, t.is_transfer, t.amount_cents, "
                        + "coalesce(t.clean_description, t.description) as description, " + TO_ACCOUNT + " as to_account, " + SHOP_TYPE + " as shop_type "
                        + "from transactions t join account a on a.id = t.account_id where t.id in (:ids)")
                .param("ids", inboxIds)
                .query((RowCallbackHandler) rs -> {
                    boolean transfer = rs.getInt("is_transfer") == 1;
                    if (!transfer && rs.getLong("amount_cents") < 0) {
                        Scope scope = Scope.parse(rs.getString("scope"));
                        long id = rs.getLong("id");
                        ShopKinds.guess(rs.getString("shop_type"), rs.getString("counterparty"), rs.getBoolean("to_account"), rs.getString("description"))
                                .ifPresent(guess -> guesses.put(id, new Guessed(scope, guess)));
                    }
                    String key = transfer ? null : suggestionKey(rs.getString("scope"), rs.getString("counterparty"));
                    if (key != null) {
                        keyOfRow.put(rs.getLong("id"), key);
                        scopeOfKey.put(key, Scope.parse(rs.getString("scope")));
                    }
                    if (key != null || guesses.containsKey(rs.getLong("id"))) {
                        LocalDate booked = LocalDate.parse(rs.getString("booking_date"));
                        if (oldest[0] == null || booked.isBefore(oldest[0])) {
                            oldest[0] = booked;
                        }
                    }
                });
        if (keyOfRow.isEmpty() && guesses.isEmpty()) {
            return result;
        }
        boolean nameless = guesses.keySet().stream().anyMatch(id -> !keyOfRow.containsKey(id));
        Set<String> kinds = guesses.values().stream().map(g -> g.guess().kind()).collect(Collectors.toSet());
        // How many payments of each kind of shop have each category, most recent first, and the kind of each name read so far.
        Map<Scope, Map<String, Map<Long, Integer>>> habits = new HashMap<>();
        Map<String, Optional<ShopKinds.Guess>> kindOfName = new HashMap<>();
        Map<Long, Category> byId = new HashMap<>();
        categories().forEach(c -> byId.put(c.id(), c));
        Map<String, List<Suggestions.Candidate>> candidates = new HashMap<>();
        Map<String, Integer> usable = new HashMap<>();
        String floor = oldest[0].minusYears(SUGGESTION_HISTORY_YEARS).toString();
        String date = "9999-12-31";
        long after = Long.MAX_VALUE;
        boolean more = true;
        while (more) {
            record Hit(String key, long categoryId) {
            }
            List<Hit> hits = new ArrayList<>();
            String[] last = new String[2];
            jdbc.sql("select t.id, t.booking_date, a.scope, " + SHOWN_COUNTERPARTY + " as counterparty, " + SUGGESTION_CATEGORY + " as category_id, "
                            + "t.amount_cents, " + TO_ACCOUNT + " as to_account, " + (guesses.isEmpty() ? "null" : SHOP_TYPE) + " as shop_type "
                            + "from transactions t join account a on a.id = t.account_id "
                            + "where t.status = 'booked' and t.no_longer_reported_at is null and t.is_transfer = 0 and t.booking_date >= ? "
                            + "and (t.booking_date < ? or (t.booking_date = ? and t.id < ?)) order by t.booking_date desc, t.id desc limit ?")
                    .params(floor, date, date, after, batchSize)
                    .query((RowCallbackHandler) rs -> {
                        last[0] = rs.getString("booking_date");
                        last[1] = rs.getString("id");
                        String key = suggestionKey(rs.getString("scope"), rs.getString("counterparty"));
                        long categoryId = rs.getLong("category_id");
                        if (rs.wasNull()) {
                            return;
                        }
                        if (key != null && scopeOfKey.containsKey(key)) {
                            hits.add(new Hit(key, categoryId));
                        }
                        if (!kinds.isEmpty() && rs.getLong("amount_cents") < 0) {
                            String type = rs.getString("shop_type");
                            String name = rs.getString("counterparty");
                            boolean toAccount = rs.getBoolean("to_account");
                            Scope scope = Scope.parse(rs.getString("scope"));
                            kindOfName.computeIfAbsent(type + "|" + toAccount + "|" + name, k -> ShopKinds.guess(type, name, toAccount, null))
                                    .filter(guess -> kinds.contains(guess.kind()))
                                    .ifPresent(guess -> habits.computeIfAbsent(scope, s -> new HashMap<>())
                                            .computeIfAbsent(guess.kind(), k -> new LinkedHashMap<>()).merge(categoryId, 1, Integer::sum));
                        }
                    });
            more = last[0] != null;
            if (more) {
                date = last[0];
                after = Long.parseLong(last[1]);
            }
            for (Hit hit : hits) {
                Category category = byId.get(hit.categoryId());
                if (category == null || !category.appliesTo(scopeOfKey.get(hit.key()))) {
                    continue;
                }
                candidates.computeIfAbsent(hit.key(), k -> new ArrayList<>())
                        .add(new Suggestions.Candidate(category.id(), category.name(), category.archived()));
                if (!category.archived()) {
                    usable.merge(hit.key(), 1, Integer::sum);
                }
            }
            if (!nameless && scopeOfKey.keySet().stream().allMatch(k -> usable.getOrDefault(k, 0) >= 2)) {
                break;
            }
        }
        Map<String, Optional<Suggestions.Suggestion>> picked = new HashMap<>();
        keyOfRow.forEach((id, key) -> picked.computeIfAbsent(key, k -> Suggestions.pick(candidates.getOrDefault(k, List.of())))
                .ifPresent(s -> result.put(id, s)));
        guesses.forEach((id, guessed) -> {
            if (!result.containsKey(id)) {
                List<Category> offered = byId.values().stream().filter(c -> !c.archived() && c.appliesTo(guessed.scope())).toList();
                String kind = guessed.guess().kind();
                ShopKinds.category(kind, habits.getOrDefault(guessed.scope(), Map.of()).getOrDefault(kind, Map.of()), offered)
                        .ifPresent(c -> result.put(id, new Suggestions.Suggestion(c.id(), c.name(), null, null, guessed.guess())));
            }
        });
        return result;
    }


    /**
     * Gives several review-inbox rows the category that was suggested for each, by hand and without a rule (issue #310): the owner saw the list
     * and confirmed it, so exactly those pairs are stored, none is worked out again. All is checked before anything is written, and one refusal
     * stores nothing: no pick or more than {@link TransactionService#PAGE_SIZE} ({@code NOTHING_CHOSEN}, {@code TOO_MANY_CHOSEN}), an unknown row
     * ({@code NOT_FOUND}), a transfer ({@code TRANSFER}), an unknown, archived or wrong-scope category (as {@link #setHand}). A row that left the
     * inbox since it was shown is left alone and not counted (hard rule 10). Returns how many rows were set. No rule is added or run.
     */
    public synchronized int acceptSuggestions(Map<Long, Long> picks) {
        int done = setHandOnRows(picks);
        LOG.info("Accepted a suggested category on {} transactions", done);
        fileFamiliarAfterChoice();
        return done;
    }

    /**
     * Gives several review-inbox rows, whatever their counterparty, the same category by hand and without a rule (issue #260). Checked as
     * {@link #acceptSuggestions} is, all or nothing: no id or more than {@link TransactionService#PAGE_SIZE} ({@code NOTHING_CHOSEN},
     * {@code TOO_MANY_CHOSEN}), an unknown row ({@code NOT_FOUND}), a transfer ({@code TRANSFER}), an unknown, archived or wrong-scope category for
     * any ticked row. A row that left the inbox since it was shown is left alone and not counted (hard rule 10). Returns how many rows were set.
     */
    public synchronized int setHandForRows(Collection<Long> ids, long categoryId) {
        Map<Long, Long> picks = new LinkedHashMap<>();
        if (ids != null) {
            ids.forEach(id -> picks.put(id, categoryId));
        }
        int done = setHandOnRows(picks);
        LOG.info("Set a category by hand on {} transactions chosen from the inbox", done);
        fileFamiliarAfterChoice();
        return done;
    }

    /** Which of these transactions are transfers between own accounts: they have no category, so a page that offers one leaves them out. */
    public Set<Long> transfersAmong(Collection<Long> ids) {
        Set<Long> found = new HashSet<>();
        for (Long id : ids) {
            jdbc.sql("select id from transactions where id = ? and is_transfer = 1").param(id).query(Long.class).list().forEach(found::add);
        }
        return found;
    }

    /** The checks and the guarded write of {@link #acceptSuggestions} and {@link #setHandForRows}: row to category pairs. Logs nothing. */
    private int setHandOnRows(Map<Long, Long> picks) {
        if (picks == null || picks.isEmpty()) {
            throw new CategoryException(CategoryException.Reason.NOTHING_CHOSEN, "transactions");
        }
        if (picks.size() > TransactionService.PAGE_SIZE) {
            throw new CategoryException(CategoryException.Reason.TOO_MANY_CHOSEN, "transactions");
        }
        Map<Long, Category> checked = new HashMap<>();
        for (Map.Entry<Long, Long> pick : picks.entrySet()) {
            Category category = checked.computeIfAbsent(pick.getValue(), id -> jdbc.sql("select id, name, scope, archived from category where id = ?")
                    .param(id)
                    .query(CategoryService::category)
                    .optional()
                    .orElseThrow(() -> new CategoryException(CategoryException.Reason.UNKNOWN_CATEGORY, "category")));
            if (category.archived()) {
                throw new CategoryException(CategoryException.Reason.ARCHIVED, "category");
            }
            Source row = source(pick.getKey()).orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
            if (row.transfer()) {
                throw new CategoryException(CategoryException.Reason.TRANSFER, "transaction");
            }
            if (!category.appliesTo(Scope.parse(row.scope()))) {
                throw new CategoryException(CategoryException.Reason.SCOPE_CONFLICT, "category");
            }
        }
        String now = Instant.now(clock).toString();
        Integer set = inTransaction.execute(status -> {
            int count = 0;
            for (Map.Entry<Long, Long> pick : picks.entrySet()) {
                // Only a row still in the inbox that is not a transfer by now: it has no hand choice, no "no category" mark and no skip mark, so there is nothing to replace or delete.
                String code = scopeCode(checked.get(pick.getValue()));
                count += jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) select t.id, ?, ? from transactions t where t.id = ? and t.is_transfer = 0 and "
                                + TransactionService.INBOX_LISTED_WHERE + FITS_SCOPE_NOW)
                        .params(pick.getValue(), now, pick.getKey(), code, code)
                        .update();
            }
            return count;
        });
        return set == null ? 0 : set;
    }

    /**
     * The rule to offer after the owner chose this transaction's category by hand: empty when it has no hand choice, or neither a counterparty
     * nor a usable IBAN to base a rule on.
     */
    public Optional<RuleOffer> offer(long transactionId) {
        Optional<Long> hand = jdbc.sql("select category_id from transaction_category where transaction_id = ?")
                .param(transactionId)
                .query(Long.class)
                .optional();
        if (hand.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql(ROW_SELECT + " where t.id = ?")
                .param(transactionId)
                .query(CategoryService::row)
                .optional()
                .flatMap(row -> RuleOffer.of(row.subject().counterparty(), row.subject().iban(), row.subject().amountCents(), hand.get(),
                        row.subject().categoryHint()));
    }

    /**
     * What a rule would catch in the review inbox.
     *
     * @param count the other inbox rows (with their clean fields) the rule matches
     * @param counterparties up to {@link #SHOWN_COUNTERPARTIES} distinct counterparties of those rows, not the source's own
     */
    public record Caught(long count, List<String> counterparties) {
    }

    /** How many other counterparties are listed with a count, so an over-broad text shows before it is saved. */
    public static final int SHOWN_COUNTERPARTIES = 5;

    /**
     * Counts the other review-inbox rows the offered rule would catch, in batches and outside any write transaction. Writes nothing. Refuses
     * what {@link #rememberRule} refuses.
     */
    public Caught countCaught(RuleInput input, long sourceTransactionId) {
        CategoryRule candidate = checkOffered(input, sourceTransactionId);
        String own = RuleMatcher.fold(jdbc.sql(ROW_SELECT + " where t.id = ?").param(sourceTransactionId).query(CategoryService::row).single()
                .subject().counterparty());
        Map<String, String> others = new LinkedHashMap<>();
        long count = 0;
        long after = 0;
        while (true) {
            List<Row> batch = jdbc.sql(ROW_SELECT + " where t.id > ? and t.id <> ? and t.clean_version is not null and "
                            + TransactionService.REVIEW_INBOX_WHERE + " order by t.id limit ?")
                    .params(after, sourceTransactionId, batchSize)
                    .query(CategoryService::row)
                    .list();
            if (batch.isEmpty()) {
                return new Caught(count, List.copyOf(others.values()));
            }
            for (Row row : batch) {
                if (!RuleMatcher.matches(candidate, row.subject())) {
                    continue;
                }
                count++;
                String shown = row.subject().counterparty();
                String folded = RuleMatcher.fold(shown);
                if (!folded.isEmpty() && !folded.equals(own) && others.size() < SHOWN_COUNTERPARTIES) {
                    others.putIfAbsent(folded, shown.strip());
                }
            }
            after = batch.getLast().id();
        }
    }

    /**
     * Saves the offered rule (last in the order, like {@link #addRule}) and gives the review-inbox rows it matches the category the current rules
     * give them, so the inbox shrinks at once; returns how many rows that was. Refused, with nothing stored, when:
     * neither a counterparty text nor an IBAN is set; there is no IBAN and the text is too general ({@link RuleOffer#tooBroad}); or the rule
     * does not match the source transaction, so an edit cannot make it an unrelated rule.
     *
     * <p>A row is written only while it is still in the inbox (booked, no hand choice, no skip mark, no rule category): a choice the owner makes
     * between the count and the write is left alone, and so is every transaction with a hand choice, the source included. This narrows decision 88
     * ("a changed rule changes no existing row") for transactions that have no category at all. The writes are in batches, each in its own short
     * transaction that starts with a write, and a row whose counterparty, description, IBAN or direction changed since it was read is not written
     * and not counted (issue #344).
     */
    public synchronized long rememberRule(RuleInput input, long sourceTransactionId) {
        checkOffered(input, sourceTransactionId);
        CategoryRule added = addRule(input);
        List<CategoryRule> rules = rules();
        String rulesAtStart = fingerprint(rules);
        record Catch(long id, CategoryRule rule, RuleMatcher.Subject read) {
        }
        long caught = 0;
        long after = 0;
        while (true) {
            if (after > 0 && !fingerprint(rules()).equals(rulesAtStart)) {
                break; // a restore swapped the database between two batches
            }
            List<Row> batch = jdbc.sql(ROW_SELECT + " where t.id > ? and t.clean_version is not null and " + TransactionService.REVIEW_INBOX_WHERE
                            + " order by t.id limit ?")
                    .params(after, batchSize)
                    .query(CategoryService::row)
                    .list();
            if (batch.isEmpty()) {
                break;
            }
            List<Catch> writes = new ArrayList<>();
            for (Row row : batch) {
                if (RuleMatcher.matches(added, row.subject())) {
                    RuleMatcher.firstMatch(rules, row.subject()).ifPresent(rule -> writes.add(new Catch(row.id(), rule, row.subject())));
                }
            }
            if (!writes.isEmpty()) {
                Integer done = inTransaction.execute(status -> {
                    int count = 0;
                    for (Catch write : writes) {
                        count += jdbc.sql("update transactions as t set rule_category_id = ?, rule_id = ?, rules_checked = 1 where t.id = ? and "
                                        + READ_VALUES_UNCHANGED + " and " + TransactionService.REVIEW_INBOX_WHERE)
                                .params(concat(new Object[] {write.rule().categoryId(), write.rule().id(), write.id()}, readValues(write.read())))
                                .update();
                    }
                    return count;
                });
                caught += done == null ? 0 : done;
            }
            after = batch.getLast().id();
        }
        LOG.info("Remembered a category rule: {} other transactions caught", caught);
        return caught;
    }

    /** The checks of an offered rule: valid as a rule, not too general, and matching the transaction it was made from. */
    private CategoryRule checkOffered(RuleInput input, long sourceTransactionId) {
        RuleInput clean = validate(input);
        if (clean.counterparty() == null && clean.iban() == null) {
            throw new CategoryException(CategoryException.Reason.NO_MATCH_FIELD, "counterparty");
        }
        if (clean.iban() == null && RuleOffer.tooBroad(clean.counterparty())) {
            throw new CategoryException(CategoryException.Reason.TOO_BROAD, "counterparty");
        }
        Row source = jdbc.sql(ROW_SELECT + " where t.id = ?")
                .param(sourceTransactionId)
                .query(CategoryService::row)
                .optional()
                .orElseThrow(() -> new CategoryException(CategoryException.Reason.NOT_FOUND, "transaction"));
        Category category = category(clean.categoryId());
        CategoryRule candidate = new CategoryRule(0, 0, clean.counterparty(), clean.iban(), clean.words(), clean.accountId(), clean.scope(),
                clean.direction(), clean.categoryId(), category.scope(), clean.hint());
        if (!RuleMatcher.matches(candidate, source.subject())) {
            throw new CategoryException(CategoryException.Reason.NOT_MATCHING_SOURCE, "counterparty");
        }
        return candidate;
    }

    // ----- what a transaction has

    /** The category and how it was set, for each of these transactions that exists (one query; pass a page's ids, not thousands). */
    public Map<Long, Assignment> assignments(Collection<Long> transactionIds) {
        Map<Long, Assignment> found = new HashMap<>();
        if (transactionIds.isEmpty()) {
            return found;
        }
        Map<Long, Category> byId = new HashMap<>();
        categories().forEach(c -> byId.put(c.id(), c));
        jdbc.sql("""
                        select t.id, h.category_id as hand_id, t.rule_category_id, t.rule_id,
                               sp.transaction_id is not null as split, sp.amount_cents <> t.amount_cents as split_review,
                               m.transaction_id is not null as none_by_hand
                        from transactions t left join transaction_category h on h.transaction_id = t.id
                             left join transaction_no_category m on m.transaction_id = t.id
                             left join transaction_split sp on sp.transaction_id = t.id
                        where t.id in (:ids)
                        """)
                .param("ids", transactionIds)
                .query((rs, row) -> {
                    long hand = rs.getLong("hand_id");
                    boolean hasHand = !rs.wasNull();
                    long rule = rs.getLong("rule_category_id");
                    boolean hasRule = !rs.wasNull();
                    long ruleId = rs.getLong("rule_id");
                    boolean hasRuleId = !rs.wasNull();
                    Assignment assignment;
                    if (rs.getInt("split") == 1) {
                        // A split decides; the hand choice and the rule columns stay as they are underneath it (hard rule 10).
                        assignment = Assignment.split(rs.getInt("split_review") == 1);
                    } else if (hasHand) {
                        assignment = of(byId.get(hand), Assignment.How.HAND, null);
                    } else if (rs.getInt("none_by_hand") == 1) {
                        assignment = Assignment.NONE_BY_HAND;
                    } else if (hasRule) {
                        // A category in the rule columns without a rule was filed automatically (docs/decisions/file-familiar-payments.md).
                        assignment = hasRuleId ? of(byId.get(rule), Assignment.How.RULE, ruleId) : of(byId.get(rule), Assignment.How.FILED, null);
                    } else {
                        assignment = Assignment.NONE;
                    }
                    found.put(rs.getLong("id"), assignment);
                    return null;
                })
                .list();
        return found;
    }

    public Assignment assignment(long transactionId) {
        return assignments(List.of(transactionId)).getOrDefault(transactionId, Assignment.NONE);
    }

    private static Assignment of(Category category, Assignment.How how, Long ruleId) {
        return category == null ? Assignment.NONE : new Assignment(category.id(), category.name(), category.archived(), how, ruleId);
    }

    // ----- running the rules

    /** One transaction as the rules see it. */
    private record Row(long id, RuleMatcher.Subject subject, Long ruleCategoryId, Long ruleId, boolean checked) {

        /** Filed automatically: a category, and no rule that gave it. */
        boolean filed() {
            return ruleCategoryId != null && ruleId == null;
        }
    }

    /** What the rule columns of a row are to hold. */
    private record Outcome(Long categoryId, Long ruleId) {
    }

    /**
     * The first rule that matches the row, else what the row was filed under automatically, as long as that still fits (money out, a category of the
     * account's scope), else nothing. So a payment once filed keeps its category when the rules look at it again, for example because its name was
     * tidied, and a past month does not change by itself.
     */
    private static Outcome outcome(List<CategoryRule> rules, Map<Long, Category> byId, Row row) {
        Optional<CategoryRule> match = RuleMatcher.firstMatch(rules, row.subject());
        if (match.isPresent()) {
            return new Outcome(match.get().categoryId(), match.get().id());
        }
        Category filed = row.filed() ? byId.get(row.ruleCategoryId()) : null;
        boolean fits = filed != null && row.subject().amountCents() < 0 && filed.appliesTo(row.subject().accountScope());
        return new Outcome(fits ? (Long) filed.id() : null, null);
    }

    private Map<Long, Category> categoriesById() {
        Map<Long, Category> byId = new HashMap<>();
        categories().forEach(c -> byId.put(c.id(), c));
        return byId;
    }

    /** The counterparty a transaction is shown and matched with (the same as {@code Transaction.shownCounterparty}), on the alias {@code t}. */
    private static final String SHOWN_COUNTERPARTY = "case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end";

    private static final String ROW_SELECT = """
            select t.id, t.account_id, a.scope, t.amount_cents,
                   case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end as counterparty,
                   coalesce(t.clean_description, t.description) as description,
                   coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban,
                   t.rule_category_id, t.rule_id, t.rules_checked,
                   """ + TransactionService.HINT_NOW + """
                    as category_hint
            from transactions t join account a on a.id = t.account_id
            """;

    /**
     * The values a writer of {@code rules_checked = 1} read, as a condition on the alias {@code t} (issues #273, #344): the shown counterparty,
     * the description, the IBAN (compared with {@code is}, so null equals null), the direction, the scope of the row's account (issue #269) and
     * the bookkeeping hint (issue #171). Its six parameters are {@link #readValues}, in this order. A delivery or an account's scope change that changed one of them after the
     * read has reset the row to 0; a write bound to this condition then touches nothing, so the reset is not lost.
     */
    private static final String READ_VALUES_UNCHANGED = TransactionService.SHOWN_NOW + " is ? "
            + "and coalesce(t.clean_description, t.description) is ? "
            + "and coalesce(t.clean_counterparty_iban, t.counterparty_iban) is ? "
            + "and " + TransactionService.DIRECTION_NOW + " = ? "
            + "and (select sa.scope from account sa where sa.id = t.account_id) = ? "
            + "and " + TransactionService.HINT_NOW + " is ?";

    /** The six parameters of {@link #READ_VALUES_UNCHANGED}: what the row showed when it was read. */
    private static Object[] readValues(RuleMatcher.Subject read) {
        return new Object[] {read.counterparty(), read.description(), read.iban(), Long.signum(read.amountCents()),
                read.accountScope().code(), read.categoryHint()};
    }

    private static Object[] concat(Object[] first, Object... second) {
        Object[] all = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, all, first.length, second.length);
        return all;
    }

    /**
     * Marks one row as looked at and gives it the result of the rules (issue #273): bound to the id, to {@code rules_checked = 0} and to the four
     * values the rules read, as the batch read them (compared with {@code is}, so null equals null). A delivery that changed one of them in
     * between has found the row at 0, so its reset did nothing; this write then touches nothing and the row stays at 0 for the next pass.
     * A row the owner marked "no category" (issue #144) is only marked as looked at, with empty rule columns.
     * The text block ends in {@code and\s} on purpose: Java strips a trailing space, and {@code \s} keeps it.
     */
    private static final String WRITE_CHECKED = """
            update transactions as t set
                rule_category_id = case when exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
                                        then null else ? end,
                rule_id = case when exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
                               then null else ? end,
                rules_checked = 1
            where t.id = ? and t.rules_checked = 0 and\s""" + READ_VALUES_UNCHANGED;

    private static Row row(ResultSet rs, int n) throws SQLException {
        long categoryId = rs.getLong("rule_category_id");
        Long ruleCategory = rs.wasNull() ? null : categoryId;
        long ruleId = rs.getLong("rule_id");
        Long rule = rs.wasNull() ? null : ruleId;
        return new Row(rs.getLong("id"), new RuleMatcher.Subject(rs.getLong("account_id"), Scope.parse(rs.getString("scope")),
                rs.getLong("amount_cents"), rs.getString("counterparty"), rs.getString("description"), rs.getString("iban"),
                rs.getString("category_hint")), ruleCategory, rule, rs.getInt("rules_checked") == 1);
    }

    /**
     * Looks at every transaction the rules have not looked at yet (and that has its clean fields), in id order, in batches, each batch
     * written in its own short transaction whose first statement is a write. Rows with a hand choice or a split are written too (issue #271): the choice wins
     * when the category is shown, and the rule columns underneath stay current. A row whose counterparty, description, IBAN or direction changed since the batch was read is not written
     * and not counted: it stays unchecked for the next pass (issue #273). Then the payments to familiar payees that no rule matched are filed
     * ({@link #fileFamiliar}). Safe to run again and again; returns how many rows the rules looked at.
     */
    public synchronized int categoriseNew() {
        int written = runRulesOnNew();
        fileFamiliar();
        return written;
    }

    private int runRulesOnNew() {
        List<CategoryRule> rules = rules();
        Map<Long, Category> byId = categoriesById();
        String rulesAtStart = fingerprint(rules);
        int written = 0;
        long after = 0;
        while (true) {
            if (after > 0 && !fingerprint(rules()).equals(rulesAtStart)) {
                // A restore swapped the database between two batches: the next pass starts from its rules.
                return written;
            }
            List<Row> batch = jdbc.sql(ROW_SELECT + " where t.id > ? and t.rules_checked = 0 and t.clean_version is not null order by t.id limit ?")
                    .params(after, batchSize)
                    .query(CategoryService::row)
                    .list();
            if (batch.isEmpty()) {
                return written;
            }
            Integer done = inTransaction.execute(status -> {
                int count = 0;
                for (Row row : batch) {
                    Outcome outcome = outcome(rules, byId, row);
                    // A row the owner marked "no category" (issue #144) is only marked as looked at, and keeps its rule columns empty.
                    count += jdbc.sql(WRITE_CHECKED)
                            .params(concat(new Object[] {outcome.categoryId(), outcome.ruleId(), row.id()}, readValues(row.subject())))
                            .update();
                }
                return count;
            });
            written += done == null ? 0 : done;
            after = batch.getLast().id();
        }
    }

    // ----- filing payments to a familiar payee (docs/decisions/file-familiar-payments.md)

    /**
     * What may be filed automatically, on the alias {@code t}: a row the review inbox lists that is money out and no transfer. Money in is never
     * filed: a category makes it a refund instead of income.
     */
    private static final String MAY_BE_FILED = "t.amount_cents < 0 and t.is_transfer = 0 and " + TransactionService.INBOX_LISTED_WHERE;

    /**
     * Every choice the owner made for money out that is no transfer and not split, newest first: a category, "no category" or "leave
     * uncategorised" (the last two without a category), with the payee it was for.
     */
    private static final String PAYEE_CHOICES = "select c.category_id, c.set_at, a.scope as scope, " + SHOWN_COUNTERPARTY + """
             as counterparty
            from (select transaction_id, category_id, set_at from transaction_category
                  union all select transaction_id, null, set_at from transaction_no_category
                  union all select transaction_id, null, set_at from transaction_review_skip) c
            join transactions t on t.id = c.transaction_id join account a on a.id = t.account_id
            where t.amount_cents < 0 and t.is_transfer = 0
              and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
            order by c.set_at desc
            """;

    /**
     * Files the inbox rows of familiar payees: the category goes in the rule columns, without a rule, so every reader of a category sees it, it is
     * never stored as a choice of the owner (hard rule 10) and a choice by hand wins over it. A payee is what it is for a suggestion, the shown
     * counterparty and the scope, see {@link #payeeOf}. When it is familiar: {@link FamiliarPayee}.
     * Read in batches outside a write transaction; each batch that has something to file is one short transaction, and a row that left the inbox
     * or shows other values since it was read is not written.
     */
    private void fileFamiliar() {
        List<CategoryRule> rules = rules();
        Map<String, Long> familiar = null;
        int filed = 0;
        long after = 0;
        while (true) {
            List<Row> batch = jdbc.sql(ROW_SELECT + " where t.id > ? and t.rules_checked = 1 and t.clean_version is not null and " + MAY_BE_FILED
                            + " order by t.id limit ?")
                    .params(after, batchSize)
                    .query(CategoryService::row)
                    .list();
            if (batch.isEmpty()) {
                break;
            }
            after = batch.getLast().id();
            if (familiar == null) {
                familiar = familiarPayees(); // read only when something waits
            }
            Map<Row, Long> toFile = new LinkedHashMap<>();
            for (Row row : batch) {
                String payee = payeeOf(rules, row);
                if (payee != null && familiar.containsKey(payee)) {
                    toFile.put(row, familiar.get(payee));
                }
            }
            if (toFile.isEmpty()) {
                continue;
            }
            Integer done = inTransaction.execute(status -> {
                int count = 0;
                for (Map.Entry<Row, Long> entry : toFile.entrySet()) {
                    Row row = entry.getKey();
                    count += jdbc.sql("update transactions as t set rule_category_id = ?, rule_id = null where t.id = ? and t.rules_checked = 1 and "
                                    + READ_VALUES_UNCHANGED + " and " + MAY_BE_FILED)
                            .params(concat(new Object[] {entry.getValue(), row.id()}, readValues(row.subject())))
                            .update();
                }
                return count;
            });
            filed += done == null ? 0 : done;
        }
        if (filed > 0) {
            LOG.info("Filed {} transactions automatically", filed);
        }
    }

    /** After a choice is stored: what waits in the inbox may be familiar now. The choice stands whatever happens here; the next sync files what is left. */
    private void fileFamiliarAfterChoice() {
        try {
            fileFamiliar();
        } catch (RuntimeException e) {
            LOG.warn("Filing transactions automatically failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * The payee a row may be filed for, or null: none that is named well enough, or a rule matches the row, also one that is not applied yet (rules
     * come first, so such a row waits for them).
     */
    private static String payeeOf(List<CategoryRule> rules, Row row) {
        RuleMatcher.Subject subject = row.subject();
        if (RuleOffer.tooBroad(subject.counterparty()) || RuleMatcher.firstMatch(rules, subject).isPresent()) {
            return null;
        }
        return suggestionKey(subject.accountScope().code(), subject.counterparty());
    }

    /** Every familiar payee, with the category to file under: active and of the payee's scope. The choices are read once, as a stream. */
    private Map<String, Long> familiarPayees() {
        int needed = settings.fileAfter();
        if (needed == 0) {
            return Map.of(); // the owner switched it off
        }
        Map<String, FamiliarPayee> choices = new HashMap<>();
        Map<String, Scope> scopes = new HashMap<>();
        jdbc.sql(PAYEE_CHOICES).query((RowCallbackHandler) rs -> {
            String payee = suggestionKey(rs.getString("scope"), rs.getString("counterparty"));
            if (payee != null) {
                long categoryId = rs.getLong("category_id");
                Long chosen = rs.wasNull() ? null : categoryId;
                choices.computeIfAbsent(payee, k -> new FamiliarPayee(needed)).older(chosen, rs.getString("set_at"));
                scopes.putIfAbsent(payee, Scope.parse(rs.getString("scope")));
            }
        });
        Map<Long, Category> byId = categoriesById();
        Map<String, Long> familiar = new HashMap<>();
        choices.forEach((payee, found) -> found.category().map(byId::get)
                .filter(category -> !category.archived() && category.appliesTo(scopes.get(payee)))
                .ifPresent(category -> familiar.put(payee, category.id())));
        return familiar;
    }

    /** After the owner changed in Settings how many equal choices are needed: what waits may be filed now. What was filed before stays. */
    public void fileWaiting() {
        fileFamiliarAfterChoice();
    }

    /** Whether later payments like this transaction are filed automatically: money out to a familiar payee that no rule matches. Reads only. */
    public boolean familiar(long transactionId) {
        return jdbc.sql(ROW_SELECT + " where t.id = ? and t.amount_cents < 0").param(transactionId).query(CategoryService::row).optional()
                .map(row -> payeeOf(rules(), row))
                .map(payee -> familiarPayees().containsKey(payee))
                .orElse(false);
    }

    /** Counts what {@link #apply} would change, in batches, without writing anything. */
    public synchronized ApplyPreview preview() {
        List<CategoryRule> rules = rules();
        long[] counts = new long[4];
        walk(rules, false, counts);
        return new ApplyPreview(counts[0], counts[1], counts[2], counts[3], keptByHand(), fingerprint(rules));
    }

    /**
     * What applying did.
     *
     * @param applied false when the rules changed since the preview the caller saw: nothing was written
     * @param changed transactions whose category from a rule changed
     */
    public record ApplyResult(boolean applied, long changed) {
    }

    /**
     * Runs the rules on the existing transactions: every transaction without a category chosen by hand then has what the current rules
     * give, and one that no rule matches and that was filed automatically keeps that category. The rule columns under a hand choice or a split are refreshed as well (issue #352) but not counted: what shows does not change. Only when the ordered rules are still the ones of the preview the caller saw ({@code fingerprint}); otherwise nothing is
     * written. Written in batches, each in its own transaction, and a row the owner set by hand in between is left alone, and so is a row whose
     * counterparty, description, IBAN or direction a delivery changed since it was read: it stays unchecked and is not counted (issue #344).
     */
    public synchronized ApplyResult apply(String fingerprint) {
        List<CategoryRule> rules = rules();
        if (!fingerprint(rules).equals(fingerprint)) {
            return new ApplyResult(false, 0);
        }
        long[] counts = new long[4];
        walk(rules, true, counts);
        LOG.info("Applied the category rules: {} transactions changed", counts[0] + counts[1] + counts[2] + counts[3]);
        return new ApplyResult(true, counts[0] + counts[1] + counts[2] + counts[3]);
    }

    /** counts: added, changed, removed, other rule. */
    private void walk(List<CategoryRule> rules, boolean write, long[] counts) {
        String rulesAtStart = fingerprint(rules);
        Map<Long, Category> byId = categoriesById();
        long after = 0;
        while (true) {
            if (after > 0 && !fingerprint(rules()).equals(rulesAtStart)) {
                return;
            }
            List<Row> batch = jdbc.sql(ROW_SELECT + """
                            where t.id > ? and t.clean_version is not null
                              and not exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
                            order by t.id limit ?
                            """)
                    .params(after, batchSize)
                    .query(CategoryService::row)
                    .list();
            if (batch.isEmpty()) {
                return;
            }
            // A row under a hand choice or a split (issue #352) has its rule columns refreshed like any other, but its visible category does not
            // change, so it is written and never counted. A "no category" row keeps its columns empty and is not read at all.
            Set<Long> hidden = new HashSet<>(jdbc.sql("select t.id from transactions t where t.id in (" + String.join(",", Collections.nCopies(batch.size(), "?"))
                            + ") and (exists (select 1 from transaction_category h where h.transaction_id = t.id)"
                            + " or exists (select 1 from transaction_split sp where sp.transaction_id = t.id))")
                    .params(new ArrayList<Object>(batch.stream().map(Row::id).toList()))
                    .query(Long.class).list());
            record Change(Row row, Long category, Long rule, int kind) {
            }
            List<Change> changes = new ArrayList<>();
            for (Row row : batch) {
                Outcome outcome = outcome(rules, byId, row);
                Long category = outcome.categoryId();
                Long rule = outcome.ruleId();
                boolean same = Objects.equals(category, row.ruleCategoryId()) && Objects.equals(rule, row.ruleId());
                if (same && row.checked()) {
                    continue;
                }
                int kind = -1;
                if (!same && !hidden.contains(row.id())) {
                    kind = row.ruleCategoryId() == null ? 0 : category == null ? 2 : category.equals(row.ruleCategoryId()) ? 3 : 1;
                }
                changes.add(new Change(row, category, rule, kind));
            }
            if (write && !changes.isEmpty()) {
                inTransaction.executeWithoutResult(status -> {
                    for (Change change : changes) {
                        // Bound to the old rule columns and, as #273 does, to the four values read (issue #344): a delivery that changed one of
                        // them has reset the row to 0, and this write must not set it back to 1.
                        // A row that showed its rule result when read is left alone, and not counted, when the owner chose by hand or split it in
                        // between; a row that was already under a choice or a split only has its hidden columns refreshed.
                        String visibleGuard = hidden.contains(change.row().id()) ? ""
                                : " and not exists (select 1 from transaction_category h where h.transaction_id = t.id)"
                                        + " and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)";
                        int done = jdbc.sql("""
                                        update transactions as t set rule_category_id = ?, rule_id = ?, rules_checked = 1
                                        where t.id = ? and t.rule_category_id is ? and t.rule_id is ?
                                          and not exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
                                        """ + visibleGuard + " and " + READ_VALUES_UNCHANGED)
                                .params(concat(new Object[] {change.category(), change.rule(), change.row().id(), change.row().ruleCategoryId(),
                                        change.row().ruleId()}, readValues(change.row().subject())))
                                .update();
                        if (done == 1 && change.kind() >= 0) {
                            counts[change.kind()]++;
                        }
                    }
                });
            } else if (!write) {
                changes.stream().filter(c -> c.kind() >= 0).forEach(c -> counts[c.kind()]++);
            }
            after = batch.getLast().id();
        }
    }

    /** How many transactions the owner chose a category for, or chose "no category" for: the rules leave all of them alone. */
    public long keptByHand() {
        return jdbc.sql("select (select count(*) from transaction_category) + (select count(*) from transaction_no_category)")
                .query(Long.class).single();
    }

    /** A fingerprint of the ordered rules (and the scopes of their categories), so that applying can tell the rules changed since a preview. */
    static String fingerprint(List<CategoryRule> rules) {
        StringBuilder text = new StringBuilder();
        for (CategoryRule rule : rules) {
            text.append(rule.id()).append('|').append(rule.position()).append('|').append(rule.counterparty()).append('|')
                    .append(rule.counterpartyIban()).append('|').append(rule.descriptionWords()).append('|').append(rule.accountId()).append('|')
                    .append(rule.scope()).append('|').append(rule.direction()).append('|').append(rule.categoryId()).append('|')
                    .append(rule.categoryScope()).append('|').append(rule.categoryHint()).append('\n');
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    /**
     * Catches up after a restore or an undo has swapped the database (issue #145): the clean fields of rows that have none, transfers,
     * then the rules for rows they have not looked at, in the order of {@link #startUpPass()}. The change is already committed, so a failure in
     * one step never undoes it nor stops the next: it is logged by its exception class only (hard rule 11) and the next start-up, sync or
     * import catches up. Never {@link #apply}: a row the rules already looked at keeps the result the backup holds.
     */
    public void catchUpAfterChange() {
        try {
            cleaning.rederive();
        } catch (RuntimeException e) {
            LOG.warn("Deriving clean transaction fields failed: {}", e.getClass().getSimpleName());
        }
        transfers.recogniseAfterChange();
        try {
            int count = categoriseNew();
            if (count > 0) {
                LOG.info("Looked at the category rules for {} transactions", count);
            }
        } catch (RuntimeException e) {
            LOG.warn("Categorising transactions failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Looks at the rows an account's scope change sent back to unchecked (issue #269), after the change is committed: the rules read the
     * account's scope. A failure never undoes the account edit: it is logged by its exception class only (hard rule 11) and the next sync,
     * import or start-up catches up.
     */
    public void categoriseAfterChange() {
        try {
            int count = categoriseNew();
            if (count > 0) {
                LOG.info("Looked at the category rules for {} transactions", count);
            }
        } catch (RuntimeException e) {
            LOG.warn("Categorising transactions failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * The start-up pass (issue #378 moved its thread to {@code finances.sync.StartUpCatchUp}, which runs the fixed-cost steps after it): the
     * clean fields, then transfers, then the rules for rows they have not looked at. Synchronous; the caller supplies the thread, so
     * installing this version never delays the pages. A failure is logged by its exception class only (hard rule 11).
     */
    public void startUpPass() {
        try {
            cleaning.rederive();
            try {
                transfers.recognise();
            } catch (RuntimeException e) {
                LOG.warn("Recognising transfers failed: {}", e.getClass().getSimpleName());
            }
            int count = categoriseNew();
            if (count > 0) {
                LOG.info("Looked at the category rules for {} transactions", count);
            }
        } catch (RuntimeException e) {
            LOG.warn("Categorising transactions failed: {}", e.getClass().getSimpleName());
        }
    }

    // ----- rows

    private static String code(Scope scope) {
        return scope == null ? null : scope.code();
    }

    private static String directionCode(TransactionFilter.Direction direction) {
        return direction == null ? null : direction.name().toLowerCase(Locale.ROOT);
    }

    private static Category category(ResultSet rs, int row) throws SQLException {
        String scope = rs.getString("scope");
        return new Category(rs.getLong("id"), rs.getString("name"), scope == null ? null : Scope.parse(scope), rs.getInt("archived") == 1);
    }

    private static CategoryRule rule(ResultSet rs, int row) throws SQLException {
        String scope = rs.getString("scope");
        String direction = rs.getString("direction");
        String categoryScope = rs.getString("category_scope");
        long account = rs.getLong("account_id");
        Long accountId = rs.wasNull() ? null : account;
        return new CategoryRule(rs.getLong("id"), rs.getInt("position"), rs.getString("counterparty"), rs.getString("counterparty_iban"),
                rs.getString("description_words"), accountId, scope == null ? null : Scope.parse(scope),
                direction == null ? null : TransactionFilter.Direction.valueOf(direction.toUpperCase(Locale.ROOT)), rs.getLong("category_id"),
                categoryScope == null ? null : Scope.parse(categoryScope), rs.getString("category_hint"));
    }
}
