package finances.accounts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Fills in the clean counterparty, IBAN and description (issue #81, docs/decisions/81-clean-counterparty.md) of every
 * transaction that has none, or that was derived by an older {@link CleanText#VERSION}. {@link TransactionService}
 * already derives them for each delivery; this is for the rows that were stored before, restored from an older backup, or
 * derived by patterns that have since improved. It writes only the {@code clean_*} columns: never a delivered field, the
 * identity or anything the owner entered. After the derivation, {@link #repairTruncated()} replaces a counterparty name that was
 * delivered cut off by the one longer name seen for the same IBAN (issue #113), and fills in a missing one with the only name seen for its IBAN
 * (issue #201); it too writes only {@code clean_counterparty}.
 * Both also set {@code rules_checked = 0} on a row whose rule result is out of date because a field the category rules read changed, unless
 * the owner marked it "no category" (issues #143, #271, {@link TransactionService#RULES_MAY_RESET_WHERE}). Only a count is logged, never a counterparty, IBAN, description or amount (hard rule 11).
 */
@Service
public class CleaningService {

    private static final Logger LOG = LoggerFactory.getLogger(CleaningService.class);

    /** Rows read and written at a time: a small machine never holds more, and no write transaction is longer than this. */
    static final int BATCH_SIZE = 500;

    private final JdbcClient jdbc;
    private final TransactionTemplate inTransaction;
    private final int batchSize;

    @Autowired
    public CleaningService(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this(jdbc, transactions, BATCH_SIZE);
    }

    CleaningService(JdbcClient jdbc, PlatformTransactionManager transactions, int batchSize) {
        this.jdbc = jdbc;
        this.inTransaction = new TransactionTemplate(transactions);
        this.batchSize = batchSize;
    }

    private record Delivered(long id, String counterpartyName, String counterpartyIban, String description) {
    }

    /**
     * Derives every row that is not at the current pattern version, in batches in rows' id order, each batch in its own short
     * write transaction. A row that a delivery rewrote in between is skipped (it is already current), and so is a row whose delivered
     * text is no longer the text it was read with (a restore swapped the database in between): the update is bound to that text. Safe to run again and
     * again; returns how many rows it wrote, the repaired counterparty names included.
     */
    public synchronized int rederive() {
        int[] reset = {0};
        int written = derive(reset) + repairTruncated(reset);
        if (reset[0] > 0) {
            LOG.info("Set {} transactions back for the category rules", reset[0]);
        }
        return written;
    }

    private int derive(int[] reset) {
        int written = 0;
        long after = 0;
        while (true) {
            // The read is outside the write transaction; the transaction below starts with a write.
            List<Delivered> batch = jdbc.sql("""
                            select id, counterparty_name, counterparty_iban, description from transactions
                            where id > ? and (clean_version is null or clean_version < ?) order by id limit ?
                            """)
                    .params(after, CleanText.VERSION, batchSize)
                    .query((rs, row) -> new Delivered(rs.getLong("id"), rs.getString("counterparty_name"),
                            rs.getString("counterparty_iban"), rs.getString("description")))
                    .list();
            if (batch.isEmpty()) {
                return written;
            }
            Integer done = inTransaction.execute(status -> {
                int count = 0;
                for (Delivered row : batch) {
                    Cleaned clean = CleanText.derive(row.counterpartyName(), row.counterpartyIban(), row.description());
                    // A new derivation that changes what the category rules read (issue #143): the rules look at the row again. Bound
                    // like the write below, and run first, so the old clean values are still there to compare with.
                    String newShown = clean.description() != null ? clean.counterparty() : row.counterpartyName();
                    String newIban = clean.counterpartyIban() != null ? clean.counterpartyIban() : row.counterpartyIban();
                    reset[0] += jdbc.sql("update transactions as t set rules_checked = 0 where t.id = ? and (t.clean_version is null or t.clean_version < ?)"
                                    + " and t.counterparty_name is ? and t.counterparty_iban is ? and t.description = ?"
                                    + " and t.rules_checked = 1 and " + TransactionService.RULES_MAY_RESET_WHERE
                                    + " and (" + TransactionService.SHOWN_NOW + " is not ? or coalesce(t.clean_description, t.description) is not ?"
                                    + " or coalesce(t.clean_counterparty_iban, t.counterparty_iban) is not ?)")
                            .params(row.id(), CleanText.VERSION, row.counterpartyName(), row.counterpartyIban(), row.description(),
                                    newShown, clean.description() != null ? clean.description() : row.description(), newIban)
                            .update();
                    count += jdbc.sql("""
                                    update transactions set clean_counterparty = ?, clean_counterparty_iban = ?, clean_description = ?,
                                        clean_pattern = ?, clean_version = ?
                                    where id = ? and (clean_version is null or clean_version < ?)
                                        and counterparty_name is ? and counterparty_iban is ? and description = ?
                                    """)
                            .params(clean.counterparty(), clean.counterpartyIban(), clean.description(), clean.pattern(),
                                    CleanText.VERSION, row.id(), CleanText.VERSION, row.counterpartyName(), row.counterpartyIban(),
                                    row.description())
                            .update();
                }
                return count;
            });
            written += done == null ? 0 : done;
            after = batch.getLast().id();
        }
    }

    /** A row of the repair pass: what it was read with, so that the write can be bound to it. */
    private record Seen(long id, String bookingDate, String counterpartyName, String counterpartyIban, String description,
            String cleanCounterparty, String cleanIban, boolean derived, boolean current) {
    }

    /** A planned write of the repair: the new clean counterparty and what the row looked like when it was read. */
    private record Repair(Seen row, String target) {
    }

    /**
     * Replaces a counterparty name that arrived cut off by the longer name seen for the same IBAN ({@link TruncatedNames}), or puts a
     * row back to its own name when the evidence is gone. Rows are read in order of IBAN, one group in memory at a time, outside any
     * write transaction; the writes then go in batches, each in a short transaction of its own that starts with a write. A write is
     * bound to the clean name and the delivered text the row was read with, so a sync, a re-derive or a restore in between leaves it
     * alone. Writes only {@code clean_counterparty}, and sets {@code rules_checked = 0} on a row that has no "no category" mark (a
     * rule category it had, also under a hand choice or a split, is looked at again, issues #143, #271), so the category rules look at it again;
     * never anything the owner entered. Returns the writes.
     */
    int repairTruncated() {
        int[] reset = {0};
        int written = repairTruncated(reset);
        if (reset[0] > 0) {
            LOG.info("Set {} transactions back for the category rules", reset[0]);
        }
        return written;
    }

    private int repairTruncated(int[] reset) {
        List<Repair> plan = new ArrayList<>();
        List<Seen> group = new ArrayList<>();
        String[] key = {null};
        jdbc.sql("""
                        select id, booking_date, counterparty_name, counterparty_iban, description, clean_counterparty,
                               clean_counterparty_iban, clean_version
                        from transactions
                        where coalesce(case when clean_version is not null then clean_counterparty_iban end,
                                       nullif(replace(counterparty_iban, ' ', ''), '')) is not null
                        order by upper(coalesce(case when clean_version is not null then clean_counterparty_iban end,
                                                replace(counterparty_iban, ' ', ''))), id
                        """)
                .query(rs -> {
                    Integer version = (Integer) rs.getObject("clean_version");
                    Seen row = new Seen(rs.getLong("id"), rs.getString("booking_date"), rs.getString("counterparty_name"),
                            rs.getString("counterparty_iban"), rs.getString("description"), rs.getString("clean_counterparty"),
                            rs.getString("clean_counterparty_iban"), version != null, version != null && version == CleanText.VERSION);
                    String rowKey = ibanKey(row);
                    if (rowKey == null) {
                        return;
                    }
                    if (!rowKey.equals(key[0])) {
                        repairGroup(group, plan);
                        group.clear();
                        key[0] = rowKey;
                    }
                    group.add(row);
                });
        repairGroup(group, plan);
        int written = 0;
        for (int from = 0; from < plan.size(); from += batchSize) {
            List<Repair> batch = plan.subList(from, Math.min(plan.size(), from + batchSize));
            Integer done = inTransaction.execute(status -> {
                int count = 0;
                for (Repair repair : batch) {
                    Seen row = repair.row();
                    // The name the rules read changes: set the row back first, in the same short transaction, bound like the write.
                    reset[0] += jdbc.sql("update transactions as t set rules_checked = 0 where t.id = ? and t.clean_version = ?"
                                    + " and t.clean_counterparty is ? and t.counterparty_name is ? and t.counterparty_iban is ? and t.description = ?"
                                    + " and t.rules_checked = 1 and " + TransactionService.RULES_MAY_RESET_WHERE)
                            .params(row.id(), CleanText.VERSION, row.cleanCounterparty(), row.counterpartyName(),
                                    row.counterpartyIban(), row.description())
                            .update();
                    count += jdbc.sql("""
                                    update transactions set clean_counterparty = ?
                                    where id = ? and clean_version = ? and clean_counterparty is ?
                                        and counterparty_name is ? and counterparty_iban is ? and description = ?
                                    """)
                            .params(repair.target(), row.id(), CleanText.VERSION, row.cleanCounterparty(), row.counterpartyName(),
                                    row.counterpartyIban(), row.description())
                            .update();
                }
                return count;
            });
            written += done == null ? 0 : done;
        }
        return written;
    }

    /** Plans the repairs of one IBAN group: only rows of the current version whose clean name differs from what it should be. */
    private static void repairGroup(List<Seen> group, List<Repair> plan) {
        if (group.size() < 2 && group.stream().noneMatch(Seen::current)) {
            return;
        }
        List<TruncatedNames.Row> rows = new ArrayList<>();
        for (Seen row : group) {
            rows.add(new TruncatedNames.Row(row.id(), row.bookingDate(), baseName(row)));
        }
        Map<Long, String> targets = TruncatedNames.targets(rows);
        for (Seen row : group) {
            String target = targets.get(row.id());
            // A row without a name is filled from its IBAN (issue #201); when that evidence goes, the target is null again and the fill is taken back.
            if (row.current() && !java.util.Objects.equals(target, row.cleanCounterparty())) {
                plan.add(new Repair(row, target));
            }
        }
    }

    /** The IBAN a row is grouped by: its clean one once derived, else the delivered one, compacted; null when it has none. */
    private static String ibanKey(Seen row) {
        String iban = row.derived() ? row.cleanIban() : row.counterpartyIban();
        if (iban == null || iban.isBlank()) {
            return null;
        }
        return iban.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT);
    }

    /** The name a row has before any repair: the pure derivation again for a derived row (never the stored, possibly repaired, name). */
    private static String baseName(Seen row) {
        if (row.derived()) {
            return CleanText.derive(row.counterpartyName(), row.counterpartyIban(), row.description()).counterparty();
        }
        String name = row.counterpartyName();
        return name == null || name.isBlank() ? null : name.strip().replaceAll("\\s+", " ");
    }

    /** Once at start-up, on a thread of its own, so installing this version never delays the pages. */
    @EventListener(ApplicationReadyEvent.class)
    void start() {
        Thread thread = new Thread(() -> {
            try {
                int count = rederive();
                if (count > 0) {
                    LOG.info("Derived the clean fields of {} transactions", count);
                }
            } catch (RuntimeException e) {
                LOG.warn("Deriving the clean fields failed: {}", e.getClass().getSimpleName());
            }
        }, "clean-transactions");
        thread.setDaemon(true);
        thread.start();
    }
}
