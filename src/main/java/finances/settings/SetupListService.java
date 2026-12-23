package finances.settings;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Whether the owner hid the first setup list on Today: one moment in {@code appearance}, read on every render and never cached (a restore swaps the file). */
@Service
public class SetupListService {

    private final JdbcClient jdbc;
    private final Clock clock;

    public SetupListService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** When the list was hidden; empty while it may be shown. */
    public Optional<Instant> hiddenAt() {
        return jdbc.sql("select setup_hidden_at from appearance where id = 1 and setup_hidden_at is not null").query(String.class).optional().map(Instant::parse);
    }

    /** Hides the list; hiding it again keeps the first moment. */
    public void hide() {
        jdbc.sql("update appearance set setup_hidden_at = ? where id = 1 and setup_hidden_at is null").param(Instant.now(clock).toString()).update();
    }

    public void show() {
        jdbc.sql("update appearance set setup_hidden_at = null where id = 1").update();
    }
}
