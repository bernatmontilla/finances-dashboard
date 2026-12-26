package finances.categories;

import finances.categories.BudgetHistory.Step;
import finances.money.Money;
import finances.money.Regional;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * All the SQL on the {@code budget} table (issue #119), so there is one place that knows its columns. Only {@link BudgetService} writes it
 * on its own; {@link CategoryService#merge} calls {@link #merge} inside the transaction that moves everything else of the merged
 * category, which is why the rows cannot be left to a separate call. Nothing here opens a transaction or logs.
 */
final class BudgetRows {

    private BudgetRows() {
    }

    /** The steps of one category, oldest first. */
    static List<Step> steps(JdbcClient jdbc, long categoryId) {
        return jdbc.sql("select from_month, limit_cents from budget where category_id = ? order by from_month")
                .param(categoryId)
                .query((rs, row) -> new Step(YearMonth.parse(rs.getString("from_month")),
                        rs.getObject("limit_cents") == null ? null : rs.getLong("limit_cents")))
                .list();
    }

    /** Every row, removals included, by category then month (the CSV export, issue #213). */
    static List<StoredBudget> all(JdbcClient jdbc) {
        return jdbc.sql("select category_id, from_month, limit_cents, set_at from budget order by category_id, from_month")
                .query((rs, row) -> new StoredBudget(rs.getLong("category_id"), YearMonth.parse(rs.getString("from_month")),
                        rs.getObject("limit_cents") == null ? null : Money.ofCents(rs.getLong("limit_cents")), Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** How many rows a category has, removals included: any row means the category is in use. */
    static long count(JdbcClient jdbc, long categoryId) {
        return jdbc.sql("select count(*) from budget where category_id = ?").param(categoryId).query(Long.class).single();
    }

    /** Writes the row of {@code from}, replacing the one that is there; a null limit is a removal. */
    static void put(JdbcClient jdbc, long categoryId, YearMonth from, Long limitCents, String now) {
        jdbc.sql("""
                insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, ?, ?, ?)
                on conflict (category_id, from_month) do update set limit_cents = excluded.limit_cents, set_at = excluded.set_at
                """)
                .params(categoryId, from.toString(), limitCents, Regional.currency(), now)
                .update();
    }

    /**
     * Writes the row of {@code from} with a limit only while the category is still active and of the private scope or both, in the same
     * statement, so a budget cannot slip in behind a concurrent archive. Returns how many rows were written: 0 means the category was
     * archived (or is business only) and nothing was stored.
     */
    static int putIfActive(JdbcClient jdbc, long categoryId, YearMonth from, long limitCents, String now) {
        return jdbc.sql("""
                insert into budget (category_id, from_month, limit_cents, currency, set_at)
                select ?, ?, ?, ?, ? where exists (
                    select 1 from category where id = ? and archived = 0 and (scope is null or scope = 'private'))
                on conflict (category_id, from_month) do update set limit_cents = excluded.limit_cents, set_at = excluded.set_at
                """)
                .params(categoryId, from.toString(), limitCents, Regional.currency(), now, categoryId)
                .update();
    }

    /** Deletes the row of {@code from}, whatever it holds; returns how many rows went (0 or 1). Only for a month that has not begun (issue #199). */
    static int delete(JdbcClient jdbc, long categoryId, YearMonth from) {
        return jdbc.sql("delete from budget where category_id = ? and from_month = ?").params(categoryId, from.toString()).update();
    }

    /**
     * After a merge the spending of {@code from} is the target's, so the target's rows become the combined steps
     * ({@link BudgetHistory#combine}) and the merged category's rows are gone. Nothing happens when the merged category has no row.
     */
    static void merge(JdbcClient jdbc, long from, long to, String now) {
        List<Step> merged = steps(jdbc, from);
        if (merged.isEmpty()) {
            return;
        }
        List<Step> mine = steps(jdbc, to);
        for (Step step : BudgetHistory.combine(mine, merged)) {
            // Only the months whose limit changed are written: an unchanged row keeps the moment it was set.
            boolean unchanged = mine.stream().anyMatch(own -> own.from().equals(step.from()) && Objects.equals(own.limitCents(), step.limitCents()));
            if (!unchanged) {
                put(jdbc, to, step.from(), step.limitCents(), now);
            }
        }
        jdbc.sql("delete from budget where category_id = ?").param(from).update();
    }
}
