package finances.sync;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * The SQL of the private-expenses source: the fetches made and the moment of the newest answer applied. The expenses themselves are
 * ordinary transactions, stored only by {@code TransactionService}. No rules in here.
 */
@Component
class PrivateExpensesStore {

    /** How many fetch records are kept. */
    static final int KEEP_FETCHES = 100;

    private static final String COLUMNS = "started_at, finished_at, trigger, outcome, reason, reason_field, requested_from, as_of, added, updated, "
            + "removed, restored, would_remove, older_note";

    private final JdbcClient jdbc;

    PrivateExpensesStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Takes the single SQLite writer up front, as the first statement of a transaction; changes nothing. */
    void takeWriter() {
        jdbc.sql("update private_expenses_state set id = id where 0").update();
    }

    /** The moment of the newest answer applied, or empty while none has been. */
    Optional<Instant> appliedAsOf() {
        return jdbc.sql("select applied_as_of from private_expenses_state where id = 1").query(String.class).optional().map(Instant::parse);
    }

    void setAppliedAsOf(Instant asOf) {
        jdbc.sql("insert into private_expenses_state (id, applied_as_of) values (1, ?) on conflict (id) do update set applied_as_of = excluded.applied_as_of")
                .param(asOf.toString())
                .update();
    }

    /** Records a fetch and drops the oldest ones beyond {@value #KEEP_FETCHES}. */
    void insertFetch(PrivateExpensesFetchRow row) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("insert into private_expenses_fetch (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(row.startedAt().toString(), row.finishedAt().toString(), row.trigger(), row.outcome(), row.reason(), row.reasonField(),
                        row.requestedFrom().toString(), row.asOf() == null ? null : row.asOf().toString(), row.added(), row.updated(), row.removed(),
                        row.restored(), row.wouldRemove(), row.olderNote() ? 1 : 0)
                .update(key);
        jdbc.sql("delete from private_expenses_fetch where id not in (select id from private_expenses_fetch order by id desc limit ?)")
                .param(KEEP_FETCHES)
                .update();
    }

    /** The newest fetches, newest first. */
    List<PrivateExpensesFetchRow> fetches(int limit) {
        return jdbc.sql("select " + COLUMNS + " from private_expenses_fetch order by id desc limit ?")
                .param(limit)
                .query(PrivateExpensesStore::fetch)
                .list();
    }

    Optional<PrivateExpensesFetchRow> newest() {
        return fetches(1).stream().findFirst();
    }

    int fetchCount() {
        return jdbc.sql("select count(*) from private_expenses_fetch").query(Integer.class).single();
    }

    private static PrivateExpensesFetchRow fetch(ResultSet rs, int row) throws SQLException {
        String asOf = rs.getString("as_of");
        return new PrivateExpensesFetchRow(Instant.parse(rs.getString("started_at")), Instant.parse(rs.getString("finished_at")),
                rs.getString("trigger"), rs.getString("outcome"), rs.getString("reason"), rs.getString("reason_field"),
                LocalDate.parse(rs.getString("requested_from")), asOf == null ? null : Instant.parse(asOf), rs.getInt("added"),
                rs.getInt("updated"), rs.getInt("removed"), rs.getInt("restored"), rs.getInt("would_remove"), rs.getInt("older_note") == 1);
    }
}
