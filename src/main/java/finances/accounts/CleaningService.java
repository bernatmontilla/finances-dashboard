package finances.accounts;

import java.util.List;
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
 * identity or anything the owner entered. Nothing here logs a counterparty, IBAN, description or amount (hard rule 11).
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
     * again; returns how many rows it wrote.
     */
    public synchronized int rederive() {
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
