package finances.settings;

import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Which of the saving and budget pages the menu, the tabs and Today show (issue #846). A page is shown once something is in it, or always when the owner
 * chose {@link Choice#ALL} in Settings. Hiding is about links only: every page keeps working at its address. Like the theme it is read on every page and
 * never cached, because a restore swaps the database file under a running application.
 */
@Service
public class OptionalPages {

    /** What the owner chose. */
    public enum Choice {
        USED, ALL;

        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The choice with this stored or posted value, or nothing for a missing or unknown one. */
        public static Optional<Choice> of(String value) {
            for (Choice choice : values()) {
                if (choice.value().equals(value)) {
                    return Optional.of(choice);
                }
            }
            return Optional.empty();
        }
    }

    /**
     * Which pages are shown. Runway has nothing of its own to fill in: it answers how long savings last, so it comes with the savings goals.
     */
    public record Shown(boolean budgets, boolean reservations, boolean advances, boolean goals, boolean runway) {

        public static final Shown ALL = new Shown(true, true, true, true, true);

        public boolean everything() {
            return equals(ALL);
        }
    }

    private final JdbcClient jdbc;

    public OptionalPages(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Choice choice() {
        return jdbc.sql("select menu_pages from appearance where id = 1").query(String.class).optional().flatMap(Choice::of).orElse(Choice.USED);
    }

    public void choose(Choice choice) {
        jdbc.sql("update appearance set menu_pages = ? where id = 1").param(choice.value()).update();
    }

    public Shown shown() {
        if (choice() == Choice.ALL) {
            return Shown.ALL;
        }
        return jdbc.sql("""
                select exists (select 1 from budget) as budgets, exists (select 1 from reservation) as reservations,
                       exists (select 1 from split_advance) as advances, exists (select 1 from savings_goal) as goals""")
                .query((rs, row) -> new Shown(rs.getBoolean("budgets"), rs.getBoolean("reservations"), rs.getBoolean("advances"), rs.getBoolean("goals"),
                        rs.getBoolean("goals")))
                .single();
    }
}
