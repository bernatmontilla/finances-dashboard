package finances.sync;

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

    private final JdbcClient jdbc;

    BusinessFixedCostsStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Takes the single SQLite writer up front, as the first statement of a transaction; changes nothing. */
    void takeWriter() {
        jdbc.sql("update business_fixed_costs_state set id = id where 0").update();
    }

    /** The moment of the newest answer applied, or empty while none has been. */
    Optional<Instant> appliedAsOf() {
        return jdbc.sql("select applied_as_of from business_fixed_costs_state where id = 1").query(String.class).optional().map(Instant::parse);
    }

    void setAppliedAsOf(Instant asOf) {
        jdbc.sql("insert into business_fixed_costs_state (id, applied_as_of) values (1, ?) on conflict (id) do update set applied_as_of = excluded.applied_as_of")
                .param(asOf.toString())
                .update();
    }

    /** Replaces the whole stored list by this one (the answer is the complete list), an empty list included. */
    void replaceAll(List<BusinessFixedCost> costs) {
        jdbc.sql("delete from business_fixed_cost").update();
        for (BusinessFixedCost cost : costs) {
            jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due, counterparty) values (?, ?, ?, 'EUR', ?, ?, ?)")
                    .params(cost.id(), cost.name(), cost.amountCents(), cost.rhythm().code(), cost.nextDue().toString(), cost.counterparty())
                    .update();
        }
    }

    /** The stored list, in the order of the names (then the ids, so the order is the same every time). */
    List<BusinessFixedCost> costs() {
        return jdbc.sql("select id, name, amount_cents, rhythm, next_due, counterparty from business_fixed_cost order by name collate nocase, id")
                .query(BusinessFixedCostsStore::cost)
                .list();
    }

    /** Records a fetch and drops the oldest ones beyond {@value #KEEP_FETCHES}. */
    void insertFetch(BusinessFixedCostsFetchRow row) {
        jdbc.sql("insert into business_fixed_costs_fetch (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(row.startedAt().toString(), row.finishedAt().toString(), row.trigger(), row.outcome(), row.reason(), row.reasonField(),
                        row.asOf() == null ? null : row.asOf().toString(), row.stored(), row.olderNote() ? 1 : 0)
                .update();
        jdbc.sql("delete from business_fixed_costs_fetch where id not in (select id from business_fixed_costs_fetch order by id desc limit ?)")
                .param(KEEP_FETCHES)
                .update();
    }

    /** The newest fetches, newest first. */
    List<BusinessFixedCostsFetchRow> fetches(int limit) {
        return jdbc.sql("select " + COLUMNS + " from business_fixed_costs_fetch order by id desc limit ?")
                .param(limit)
                .query(BusinessFixedCostsStore::fetch)
                .list();
    }

    Optional<BusinessFixedCostsFetchRow> newest() {
        return fetches(1).stream().findFirst();
    }

    int fetchCount() {
        return jdbc.sql("select count(*) from business_fixed_costs_fetch").query(Integer.class).single();
    }

    private static BusinessFixedCost cost(ResultSet rs, int row) throws SQLException {
        return new BusinessFixedCost(rs.getString("id"), rs.getString("name"), rs.getLong("amount_cents"), Rhythm.parse(rs.getString("rhythm")),
                LocalDate.parse(rs.getString("next_due")), rs.getString("counterparty"));
    }

    private static BusinessFixedCostsFetchRow fetch(ResultSet rs, int row) throws SQLException {
        String asOf = rs.getString("as_of");
        return new BusinessFixedCostsFetchRow(Instant.parse(rs.getString("started_at")), Instant.parse(rs.getString("finished_at")),
                rs.getString("trigger"), rs.getString("outcome"), rs.getString("reason"), rs.getString("reason_field"),
                asOf == null ? null : Instant.parse(asOf), rs.getInt("stored"), rs.getInt("older_note") == 1);
    }
}
