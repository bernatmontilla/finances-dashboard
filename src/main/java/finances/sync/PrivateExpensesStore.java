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

    /**
     * Whether the applied answer is the current source's (issue #681): its state row has no fingerprint yet or the same one as the configured
     * address. A row stamped with another one is held. With no fingerprint (no source configured) nothing is held. The text is a fixed
     * constant; the fingerprint is always a parameter.
     */
    private static final String HELD = "source_fingerprint is not null and source_fingerprint <> ?";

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

    /** Stores the moment of the answer applied, stamped with the source it came from (null when none is configured). */
    void setAppliedAsOf(Instant asOf, String fingerprint) {
        jdbc.sql("insert into private_expenses_state (id, applied_as_of, source_fingerprint) values (1, ?, ?) "
                + "on conflict (id) do update set applied_as_of = excluded.applied_as_of, source_fingerprint = excluded.source_fingerprint")
                .params(asOf.toString(), fingerprint)
                .update();
    }

    /** The moment of the answer applied while fetching is held because the source changed (issue #681); empty when it is not, and with no fingerprint. */
    Optional<Instant> heldAsOf(String fingerprint) {
        if (fingerprint == null) {
            return Optional.empty();
        }
        return jdbc.sql("select applied_as_of from private_expenses_state where id = 1 and " + HELD).param(fingerprint).query(String.class).optional()
                .map(Instant::parse);
    }

    /** Stamps the applied answer and the fetch records that have no fingerprint yet with the current one. A source with no fingerprint does nothing. */
    void claimUnmarked(String fingerprint) {
        if (fingerprint == null) {
            return;
        }
        jdbc.sql("update private_expenses_state set source_fingerprint = ? where source_fingerprint is null").param(fingerprint).update();
        jdbc.sql("update private_expenses_fetch set source_fingerprint = ? where source_fingerprint is null").param(fingerprint).update();
    }

    /** "Same source": the applied answer and the fetch records of the other address become the current source's. Idempotent. */
    void keepSameSource(String fingerprint) {
        if (fingerprint == null) {
            return;
        }
        jdbc.sql("update private_expenses_state set source_fingerprint = ? where " + HELD).params(fingerprint, fingerprint).update();
        jdbc.sql("update private_expenses_fetch set source_fingerprint = ? where " + HELD).params(fingerprint, fingerprint).update();
    }

    /**
     * "Another source": forgets the applied answer of the earlier source, so the next fetch asks from the start of last year and its {@code as_of} is
     * compared with nothing. Only when fetching is held; returns whether it was. The fetch records keep their stamp and stay marked.
     */
    boolean forgetEarlierSource(String fingerprint) {
        if (fingerprint == null) {
            return false;
        }
        return jdbc.sql("delete from private_expenses_state where id = 1 and " + HELD).param(fingerprint).update() > 0;
    }

    /** Records a fetch with no source stamp (tests of the list of fetches); the service always says which source. */
    void insertFetch(PrivateExpensesFetchRow row) {
        insertFetch(row, null);
    }

    /** Records a fetch made from the source with {@code fingerprint} (null when none is configured) and drops the oldest ones beyond {@value #KEEP_FETCHES}. */
    void insertFetch(PrivateExpensesFetchRow row, String fingerprint) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("insert into private_expenses_fetch (" + COLUMNS + ", source_fingerprint) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(row.startedAt().toString(), row.finishedAt().toString(), row.trigger(), row.outcome(), row.reason(), row.reasonField(),
                        row.requestedFrom().toString(), row.asOf() == null ? null : row.asOf().toString(), row.added(), row.updated(), row.removed(),
                        row.restored(), row.wouldRemove(), row.olderNote() ? 1 : 0, fingerprint)
                .update(key);
        jdbc.sql("delete from private_expenses_fetch where id not in (select id from private_expenses_fetch order by id desc limit ?)")
                .param(KEEP_FETCHES)
                .update();
    }

    /**
     * The newest fetches, newest first. A fetch stamped with a source other than {@code fingerprint} is marked
     * {@link PrivateExpensesFetchRow#earlierSource()}; an unstamped one reads as the current source's, and with no fingerprint nothing is marked
     * (issue #681).
     */
    List<PrivateExpensesFetchRow> fetches(int limit, String fingerprint) {
        return jdbc.sql("select " + COLUMNS + ", source_fingerprint from private_expenses_fetch order by id desc limit ?")
                .param(limit)
                .query((rs, row) -> fetch(rs, fingerprint))
                .list();
    }

    Optional<PrivateExpensesFetchRow> newest() {
        return fetches(1, null).stream().findFirst();
    }

    int fetchCount() {
        return jdbc.sql("select count(*) from private_expenses_fetch").query(Integer.class).single();
    }

    private static PrivateExpensesFetchRow fetch(ResultSet rs, String current) throws SQLException {
        String asOf = rs.getString("as_of");
        String stamped = rs.getString("source_fingerprint");
        boolean earlier = current != null && stamped != null && !stamped.equals(current);
        return new PrivateExpensesFetchRow(Instant.parse(rs.getString("started_at")), Instant.parse(rs.getString("finished_at")),
                rs.getString("trigger"), rs.getString("outcome"), rs.getString("reason"), rs.getString("reason_field"),
                LocalDate.parse(rs.getString("requested_from")), asOf == null ? null : Instant.parse(asOf), rs.getInt("added"),
                rs.getInt("updated"), rs.getInt("removed"), rs.getInt("restored"), rs.getInt("would_remove"), rs.getInt("older_note") == 1, earlier);
    }
}
