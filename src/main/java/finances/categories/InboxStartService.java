package finances.categories;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The inbox start date (issue #309): one row in {@code review_inbox_start}, written only here. The review inbox and its counts list only rows
 * booked on or after it ({@code TransactionService.INBOX_LISTED_WHERE} reads the row itself, in the same query). It is never cached, because
 * a restore swaps the database file under a running application. A date is not an amount or a secret, but only the fact of a change is logged.
 */
@Service
public class InboxStartService {

    private static final Logger LOG = LoggerFactory.getLogger(InboxStartService.class);

    /** What is stored: the start date and when it was last saved (nothing until the owner first saves). */
    public record Stored(LocalDate startDate, Instant changedAt) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    public InboxStartService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The day the inbox starts asking: rows booked on or after it are in the inbox. */
    public LocalDate start() {
        return stored().startDate();
    }

    public Stored stored() {
        return jdbc.sql("select start_date, changed_at from review_inbox_start where id = 1")
                .query((rs, row) -> {
                    String changed = rs.getString("changed_at");
                    return new Stored(LocalDate.parse(rs.getString("start_date")), changed == null ? null : Instant.parse(changed));
                })
                .optional()
                .orElseThrow(() -> new IllegalStateException("the inbox start row is missing"));
    }

    /** Saves the date and the moment of the save. Moving it never touches a transaction, a category or a mark. */
    public void set(LocalDate date) {
        jdbc.sql("update review_inbox_start set start_date = :date, changed_at = :at where id = 1")
                .param("date", date.toString())
                .param("at", Instant.now(clock).toString())
                .update();
        LOG.info("Inbox start date changed");
    }
}
