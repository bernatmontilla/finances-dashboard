package finances.sync;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** The SQL of the after-tax source: the values received and the fetches made. No rules in here. */
@Component
class AfterTaxStore {

    /** How many fetch records are kept; the value history is never pruned. */
    static final int KEEP_FETCHES = 100;

    private static final String VALUE = "select id, received_at, as_of, available_cents, gross_balance_cents, mismatch from after_tax_value";

    private final JdbcClient jdbc;

    AfterTaxStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The values of the current source (issue #45): the ones stamped with {@code fingerprint}, or not stamped yet. A value stamped with another
     * fingerprint is set apart. With no fingerprint (no source configured) nothing is set apart. The text is a fixed constant; the fingerprint
     * is only ever a bound parameter.
     */
    private static final String OF_SOURCE = " where (source_fingerprint is null or source_fingerprint = ?)";
    private static final String SET_APART = "source_fingerprint is not null and source_fingerprint <> ?";

    /**
     * The current value: the one with the latest {@code as_of}, and when two share it the one received last. Moments are
     * compared as instants, never as text ({@code ...:00Z} sorts after {@code ...:00.500Z} although it is earlier). The history
     * is one row per distinct answer, so reading every moment and choosing here is cheap. A value of another source is not a candidate.
     */
    Optional<AfterTaxValue> current(String fingerprint) {
        record Moment(long id, Instant asOf) {
        }
        String sql = fingerprint == null ? "select id, as_of from after_tax_value" : "select id, as_of from after_tax_value" + OF_SOURCE;
        var query = jdbc.sql(sql);
        if (fingerprint != null) {
            query = query.param(fingerprint);
        }
        return query
                .query((rs, row) -> new Moment(rs.getLong("id"), Instant.parse(rs.getString("as_of"))))
                .list().stream()
                .max(Comparator.comparing(Moment::asOf).thenComparingLong(Moment::id))
                .flatMap(moment -> jdbc.sql(VALUE + " where id = ?").param(moment.id()).query(AfterTaxStore::bare).optional())
                .map(this::withLines);
    }

    /** Whether any stored value of the current source is this same answer (hard rule 10: reading the same data twice stores nothing twice). */
    boolean holds(AfterTaxValue value, String fingerprint) {
        return history(fingerprint).stream().anyMatch(stored -> stored.sameAnswerAs(value));
    }

    /** The values of the current source received, oldest first. */
    List<AfterTaxValue> history(String fingerprint) {
        var query = fingerprint == null ? jdbc.sql(VALUE + " order by id") : jdbc.sql(VALUE + OF_SOURCE + " order by id").param(fingerprint);
        return query.query(AfterTaxStore::bare).list().stream().map(this::withLines).toList();
    }

    /** Every value stored, oldest first, each with whether it is set apart (the export, issue #45). */
    List<AfterTaxService.StoredValue> everyValue(String fingerprint) {
        List<AfterTaxService.StoredValue> all = new java.util.ArrayList<>();
        for (AfterTaxValue value : jdbc.sql(VALUE + " order by id").query(AfterTaxStore::bare).list()) {
            all.add(new AfterTaxService.StoredValue(withLines(value), false));
        }
        if (fingerprint == null) {
            return all;
        }
        java.util.Set<Long> apart = new java.util.HashSet<>(
                jdbc.sql("select id from after_tax_value where " + SET_APART).param(fingerprint).query(Long.class).list());
        return all.stream().map(entry -> new AfterTaxService.StoredValue(entry.value(), apart.contains(entry.value().id()))).toList();
    }

    /** What is set apart: how many values, and the earliest and latest {@code as_of} (compared as instants); empty when nothing is. */
    Optional<AfterTaxSourceChange> setApart(String fingerprint) {
        if (fingerprint == null) {
            return Optional.empty();
        }
        List<Instant> moments = jdbc.sql("select as_of from after_tax_value where " + SET_APART).param(fingerprint)
                .query((rs, row) -> Instant.parse(rs.getString("as_of"))).list();
        if (moments.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new AfterTaxSourceChange(moments.size(), moments.stream().min(Comparator.naturalOrder()).orElseThrow(),
                moments.stream().max(Comparator.naturalOrder()).orElseThrow()));
    }

    /** Stamps the values and the fetch records that have no fingerprint yet with the current one; returns how many values. */
    int claimUnmarked(String fingerprint) {
        if (fingerprint == null) {
            return 0;
        }
        jdbc.sql("update after_tax_fetch set source_fingerprint = ? where source_fingerprint is null").param(fingerprint).update();
        return jdbc.sql("update after_tax_value set source_fingerprint = ? where source_fingerprint is null").param(fingerprint).update();
    }

    /**
     * "Same source": the set-apart values become the current source's; returns how many. The caller holds the transaction. A value of the
     * current source that is the same answer as a set-apart one (the new address answered what the old one had said, issue #629) is deleted
     * with its lines first, so the older row stays and nothing is listed twice (hard rule 10); "the same answer" is the rule of
     * {@link AfterTaxValue#sameAnswerAs}, as {@code AfterTaxService.record} uses it.
     */
    int keepOldHistory(String fingerprint) {
        if (fingerprint == null) {
            return 0;
        }
        List<AfterTaxValue> setApart = jdbc.sql(VALUE + " where " + SET_APART + " order by id").param(fingerprint)
                .query(AfterTaxStore::bare).list().stream().map(this::withLines).toList();
        List<AfterTaxValue> held = history(fingerprint);
        for (AfterTaxValue row : held) {
            // Two different answers for one moment: the one received last is the one shown ({@link #current}), so a row is deleted only
            // when every other value at its moment, of the current source and of the set-apart ones, is the same answer; otherwise
            // deleting it could change the figure shown.
            boolean othersAgree = Stream.concat(held.stream(), setApart.stream())
                    .filter(other -> other.id() != row.id() && other.asOf().equals(row.asOf()))
                    .allMatch(other -> other.sameAnswerAs(row));
            if (othersAgree && setApart.stream().anyMatch(old -> old.sameAnswerAs(row))) {
                jdbc.sql("delete from after_tax_reserved where value_id = ?").param(row.id()).update();
                jdbc.sql("delete from after_tax_value where id = ?").param(row.id()).update();
            }
        }
        // The fetch records of the earlier address belong to the same source now, so none of them is marked any more (issue #625).
        jdbc.sql("update after_tax_fetch set source_fingerprint = ? where " + SET_APART).params(fingerprint, fingerprint).update();
        return jdbc.sql("update after_tax_value set source_fingerprint = ? where " + SET_APART).params(fingerprint, fingerprint).update();
    }

    /** Deletes the reserved lines and then the set-apart values (the caller holds the transaction); returns how many values. */
    int removeOldHistory(String fingerprint) {
        if (fingerprint == null) {
            return 0;
        }
        jdbc.sql("delete from after_tax_reserved where value_id in (select id from after_tax_value where " + SET_APART + ")")
                .param(fingerprint).update();
        return jdbc.sql("delete from after_tax_value where " + SET_APART).param(fingerprint).update();
    }

    long insertValue(AfterTaxValue value, String fingerprint) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, gross_balance_cents, mismatch, source_fingerprint) values (?, ?, ?, ?, ?, ?)")
                .params(value.receivedAt().toString(), value.asOf().toString(), value.availableCents(), value.grossBalanceCents(),
                        value.mismatch() ? 1 : 0, fingerprint)
                .update(key);
        long id = key.getKey().longValue();
        int position = 0;
        for (AfterTaxValue.Reserved line : value.reserved()) {
            jdbc.sql("insert into after_tax_reserved (value_id, position, label, amount_cents) values (?, ?, ?, ?)")
                    .params(id, position++, line.label(), line.amountCents())
                    .update();
        }
        return id;
    }

    /** Records a fetch that is not stamped with a source (it reads as the current one until the next start stamps it). */
    long insertFetch(AfterTaxFetchRow row) {
        return insertFetch(row, null);
    }

    /**
     * Records a fetch made from the source with {@code fingerprint} (issue #625; null when none is configured) and drops the oldest ones
     * beyond {@value #KEEP_FETCHES}; returns its id.
     */
    long insertFetch(AfterTaxFetchRow row, String fingerprint) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("insert into after_tax_fetch (started_at, finished_at, trigger, outcome, reason, http_status, source_fingerprint) values (?, ?, ?, ?, ?, ?, ?)")
                .params(row.startedAt().toString(), row.finishedAt().toString(), row.trigger(), row.ok() ? "ok" : "failed", row.reason(),
                        row.httpStatus(), fingerprint)
                .update(key);
        long id = key.getKey().longValue();
        jdbc.sql("delete from after_tax_fetch where id not in (select id from after_tax_fetch order by id desc limit ?)")
                .param(KEEP_FETCHES)
                .update();
        return id;
    }

    /** Sets the note of a fetch that went well (the reason column of an ok row says what was special about it). */
    void setReason(long fetchId, String reason) {
        jdbc.sql("update after_tax_fetch set reason = ? where id = ?").params(reason, fetchId).update();
    }

    /** The newest fetches, newest first, none of them marked as from an earlier source. */
    List<AfterTaxFetchRow> fetches(int limit) {
        return fetches(limit, null);
    }

    /**
     * The newest fetches, newest first. With the current {@code fingerprint}, a fetch stamped with another one is marked
     * {@link AfterTaxFetchRow#earlierSource()}; an unstamped one reads as the current source's (issue #625).
     */
    List<AfterTaxFetchRow> fetches(int limit, String fingerprint) {
        return jdbc.sql("select started_at, finished_at, trigger, outcome, reason, http_status, source_fingerprint from after_tax_fetch order by id desc limit ?")
                .param(limit)
                .query((rs, row) -> fetch(rs, fingerprint))
                .list();
    }

    int fetchCount() {
        return jdbc.sql("select count(*) from after_tax_fetch").query(Integer.class).single();
    }

    private static AfterTaxValue bare(ResultSet rs, int row) throws SQLException {
        long gross = rs.getLong("gross_balance_cents");
        Long grossOrNull = rs.wasNull() ? null : gross;
        return new AfterTaxValue(rs.getLong("id"), Instant.parse(rs.getString("received_at")), Instant.parse(rs.getString("as_of")),
                rs.getLong("available_cents"), grossOrNull, rs.getInt("mismatch") == 1, List.of());
    }

    private AfterTaxValue withLines(AfterTaxValue value) {
        List<AfterTaxValue.Reserved> reserved = jdbc
                .sql("select label, amount_cents from after_tax_reserved where value_id = ? order by position")
                .param(value.id())
                .query((r, i) -> new AfterTaxValue.Reserved(r.getString("label"), r.getLong("amount_cents")))
                .list();
        return new AfterTaxValue(value.id(), value.receivedAt(), value.asOf(), value.availableCents(), value.grossBalanceCents(),
                value.mismatch(), reserved);
    }

    private static AfterTaxFetchRow fetch(ResultSet rs, String current) throws SQLException {
        int status = rs.getInt("http_status");
        Integer statusOrNull = rs.wasNull() ? null : status;
        String stamped = rs.getString("source_fingerprint");
        boolean earlier = current != null && stamped != null && !stamped.equals(current);
        return new AfterTaxFetchRow(Instant.parse(rs.getString("started_at")), Instant.parse(rs.getString("finished_at")),
                rs.getString("trigger"), "ok".equals(rs.getString("outcome")), rs.getString("reason"), statusOrNull, earlier);
    }
}
