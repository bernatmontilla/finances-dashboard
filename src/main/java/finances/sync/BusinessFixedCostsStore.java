package finances.sync;

import finances.money.Regional;
import finances.money.Rhythm;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The SQL of the business-fixed-costs source: the list of the newest answer applied, the moment of that answer and the fetches made. No
 * rules in here. Nothing in these tables is entered by the owner, and the owner's own {@code fixed_cost} table is never read or written.
 */
@Component
class BusinessFixedCostsStore {

    /** How many fetch records are kept. */
    static final int KEEP_FETCHES = 100;

    private static final String COLUMNS = "started_at, finished_at, trigger, outcome, reason, reason_field, as_of, stored, older_note";

    /**
     * Whether the stored list is the current source's (issue #626): its state row has no fingerprint yet or the same one as the configured
     * address. A list stamped with another one is set apart. With no fingerprint (no source configured) nothing is set apart. The text is a
     * fixed constant; the fingerprint is always a parameter.
     */
    private static final String SET_APART = "source_fingerprint is not null and source_fingerprint <> ?";

    private final JdbcClient jdbc;

    BusinessFixedCostsStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Takes the single SQLite writer up front, as the first statement of a transaction; changes nothing. */
    void takeWriter() {
        jdbc.sql("update business_fixed_costs_state set id = id where 0").update();
    }

    /** Whether the stored list is set apart: stamped with a source other than {@code fingerprint}. Never with no fingerprint. */
    private boolean setApart(String fingerprint) {
        if (fingerprint == null) {
            return false;
        }
        return jdbc.sql("select count(*) from business_fixed_costs_state where id = 1 and " + SET_APART).param(fingerprint).query(Integer.class)
                .single() > 0;
    }

    /** The moment of the newest answer of the current source applied, or empty while none has been (and while the list is set apart). */
    Optional<Instant> appliedAsOf(String fingerprint) {
        if (setApart(fingerprint)) {
            return Optional.empty();
        }
        return jdbc.sql("select applied_as_of from business_fixed_costs_state where id = 1").query(String.class).optional().map(Instant::parse);
    }

    /** Stores the moment of the answer applied, stamped with the source it came from (null when none is configured). */
    void setAppliedAsOf(Instant asOf, String fingerprint) {
        jdbc.sql("insert into business_fixed_costs_state (id, applied_as_of, source_fingerprint) values (1, ?, ?) "
                + "on conflict (id) do update set applied_as_of = excluded.applied_as_of, source_fingerprint = excluded.source_fingerprint")
                .params(asOf.toString(), fingerprint)
                .update();
    }

    /** Replaces the whole stored list by this one (the answer is the complete list), an empty list included. */
    void replaceAll(List<BusinessFixedCost> costs) {
        jdbc.sql("delete from business_fixed_cost").update();
        for (BusinessFixedCost cost : costs) {
            jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due, counterparty) "
                    + "values (?, ?, ?, ?, ?, ?, ?)")
                    .params(cost.id(), cost.name(), cost.amountCents(), Regional.currency(), cost.rhythm().code(), cost.nextDue().toString(),
                            cost.counterparty())
                    .update();
        }
    }

    /** The stored list of the current source, in the order of the names (then the ids, so the order is the same every time); empty while it is set apart. */
    List<BusinessFixedCost> costs(String fingerprint) {
        if (setApart(fingerprint)) {
            return List.of();
        }
        return jdbc.sql("select id, name, amount_cents, rhythm, next_due, counterparty from business_fixed_cost order by name collate nocase, id")
                .query(BusinessFixedCostsStore::cost)
                .list();
    }

    /** What is set apart: how many costs and the moment of their answer; empty when nothing is, and always with no fingerprint. */
    Optional<BusinessFixedCostsSourceChange> setApartList(String fingerprint) {
        if (!setApart(fingerprint)) {
            return Optional.empty();
        }
        int count = jdbc.sql("select count(*) from business_fixed_cost").query(Integer.class).single();
        Instant asOf = jdbc.sql("select applied_as_of from business_fixed_costs_state where id = 1").query(String.class).single().transform(Instant::parse);
        return Optional.of(new BusinessFixedCostsSourceChange(count, asOf));
    }

    /** Stamps the list and the fetch records that have no fingerprint yet with the current one. A source with no fingerprint does nothing. */
    void claimUnmarked(String fingerprint) {
        if (fingerprint == null) {
            return;
        }
        jdbc.sql("update business_fixed_costs_state set source_fingerprint = ? where source_fingerprint is null").param(fingerprint).update();
        jdbc.sql("update business_fixed_costs_fetch set source_fingerprint = ? where source_fingerprint is null").param(fingerprint).update();
    }

    /** "Same source": the set-apart list and the fetch records of the other address become the current source's. Idempotent. */
    void keepOldList(String fingerprint) {
        if (fingerprint == null) {
            return;
        }
        jdbc.sql("update business_fixed_costs_state set source_fingerprint = ? where " + SET_APART).params(fingerprint, fingerprint).update();
        jdbc.sql("update business_fixed_costs_fetch set source_fingerprint = ? where " + SET_APART).params(fingerprint, fingerprint).update();
    }

    /** Records a fetch with no source stamp (tests of the list of fetches); the service always says which source. */
    void insertFetch(BusinessFixedCostsFetchRow row) {
        insertFetch(row, null);
    }

    /** Records a fetch made from the source with {@code fingerprint} (null when none is configured) and drops the oldest ones beyond {@value #KEEP_FETCHES}. */
    void insertFetch(BusinessFixedCostsFetchRow row, String fingerprint) {
        jdbc.sql("insert into business_fixed_costs_fetch (" + COLUMNS + ", source_fingerprint) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(row.startedAt().toString(), row.finishedAt().toString(), row.trigger(), row.outcome(), row.reason(), row.reasonField(),
                        row.asOf() == null ? null : row.asOf().toString(), row.stored(), row.olderNote() ? 1 : 0, fingerprint)
                .update();
        jdbc.sql("delete from business_fixed_costs_fetch where id not in (select id from business_fixed_costs_fetch order by id desc limit ?)")
                .param(KEEP_FETCHES)
                .update();
    }

    /**
     * The newest fetches, newest first. A fetch stamped with a source other than {@code fingerprint} is marked
     * {@link BusinessFixedCostsFetchRow#earlierSource()}; an unstamped one reads as the current source's, and with no fingerprint nothing is
     * marked (issue #626).
     */
    List<BusinessFixedCostsFetchRow> fetches(int limit, String fingerprint) {
        return jdbc.sql("select " + COLUMNS + ", source_fingerprint from business_fixed_costs_fetch order by id desc limit ?")
                .param(limit)
                .query((rs, row) -> fetch(rs, fingerprint))
                .list();
    }

    Optional<BusinessFixedCostsFetchRow> newest() {
        return fetches(1, null).stream().findFirst();
    }

    int fetchCount() {
        return jdbc.sql("select count(*) from business_fixed_costs_fetch").query(Integer.class).single();
    }

    private static BusinessFixedCost cost(ResultSet rs, int row) throws SQLException {
        return new BusinessFixedCost(rs.getString("id"), rs.getString("name"), rs.getLong("amount_cents"), Rhythm.parse(rs.getString("rhythm")),
                LocalDate.parse(rs.getString("next_due")), rs.getString("counterparty"));
    }

    private static BusinessFixedCostsFetchRow fetch(ResultSet rs, String current) throws SQLException {
        String asOf = rs.getString("as_of");
        String stamped = rs.getString("source_fingerprint");
        boolean earlier = current != null && stamped != null && !stamped.equals(current);
        return new BusinessFixedCostsFetchRow(Instant.parse(rs.getString("started_at")), Instant.parse(rs.getString("finished_at")),
                rs.getString("trigger"), rs.getString("outcome"), rs.getString("reason"), rs.getString("reason_field"),
                asOf == null ? null : Instant.parse(asOf), rs.getInt("stored"), rs.getInt("older_note") == 1, earlier);
    }
}
