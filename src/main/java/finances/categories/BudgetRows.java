package finances.categories;

import finances.categories.BudgetHistory.Step;
import java.time.YearMonth;
import java.util.List;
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

    /** How many rows a category has, removals included: any row means the category is in use. */
    static long count(JdbcClient jdbc, long categoryId) {
        return jdbc.sql("select count(*) from budget where category_id = ?").param(categoryId).query(Long.class).single();
    }

    /** Writes the row of {@code from}, replacing the one that is there; a null limit is a removal. */
    static void put(JdbcClient jdbc, long categoryId, YearMonth from, Long limitCents, String now) {
        jdbc.sql("""
                insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, ?, 'EUR', ?)
                on conflict (category_id, from_month) do update set limit_cents = excluded.limit_cents, set_at = excluded.set_at
                """)
                .params(categoryId, from.toString(), limitCents, now)
                .update();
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
        for (Step step : BudgetHistory.combine(steps(jdbc, to), merged)) {
            put(jdbc, to, step.from(), step.limitCents(), now);
        }
        jdbc.sql("delete from budget where category_id = ?").param(from).update();
    }
}
