package finances.settings;

import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * How the owner wants the business to count in net worth ({@code docs/decisions/business-in-net-worth.md}): one value in {@code appearance}, read on every use
 * and never cached, because a restore swaps the database file under a running application. What each choice counts is decided in {@code NetWorthService}.
 */
@Service
public class BusinessInNetWorth {

    /** What the owner chose. */
    public enum Choice {
        /** Business available, instead of the balances of the business current and savings accounts. */
        AVAILABLE,
        /** The balances of the business accounts, before taxes. */
        ACCOUNTS,
        /** Nothing of the business. */
        NONE;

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

    private final JdbcClient jdbc;

    public BusinessInNetWorth(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Choice choice() {
        return jdbc.sql("select net_worth_business from appearance where id = 1").query(String.class).optional().flatMap(Choice::of).orElse(Choice.AVAILABLE);
    }

    public void choose(Choice choice) {
        jdbc.sql("update appearance set net_worth_business = ? where id = 1").param(choice.value()).update();
    }
}
