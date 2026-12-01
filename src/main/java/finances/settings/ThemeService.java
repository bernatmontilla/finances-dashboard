package finances.settings;

import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The theme of the pages (issue #305): one row in {@code appearance}, written only here. It is read on every page render and never cached, because a
 * restore swaps the database file under a running application. The theme is not money and not a secret; nothing here is logged anyway (hard rule 11).
 */
@Service
public class ThemeService {

    /** What is stored: the theme and when it was last saved (nothing until the owner first saves). */
    public record Stored(Theme theme, Instant changedAt) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    public ThemeService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The chosen theme; {@link Theme#SYSTEM} when the row holds anything this version does not know. */
    public Theme current() {
        return jdbc.sql("select theme from appearance where id = 1").query(String.class).optional().flatMap(Theme::of).orElse(Theme.SYSTEM);
    }

    public Stored stored() {
        return jdbc.sql("select theme, changed_at from appearance where id = 1")
                .query((rs, row) -> {
                    String changed = rs.getString("changed_at");
                    return new Stored(Theme.of(rs.getString("theme")).orElse(Theme.SYSTEM), changed == null ? null : Instant.parse(changed));
                })
                .optional()
                .orElse(new Stored(Theme.SYSTEM, null));
    }

    public void set(Theme theme) {
        jdbc.sql("update appearance set theme = :theme, changed_at = :at where id = 1")
                .param("theme", theme.value())
                .param("at", Instant.now(clock).toString())
                .update();
    }
}
