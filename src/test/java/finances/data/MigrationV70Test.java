package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database from before the choice of a currency keeps every row and stays in euro (docs/decisions/main-currency.md). Fictional data only. */
class MigrationV70Test {

    @Test
    void anOlderDatabaseKeepsItsRowsAndIsInEuro(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("69").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'csv', '2026-01-01T10:00:00Z')").update();
        jdbc.sql("insert into balance (account_id, amount_cents, balance_date, entered_at) values (1, 12345, '2026-01-31', '2026-02-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, status, source, first_seen_at, last_seen_at, raw, fingerprint, occurrence)"
                + " values (7, 1, '2026-01-30', -1234, 'Corner Grocery', 'booked', 'csv', 'x', 'x', 'raw', 'f', 1)").update();
        jdbc.sql("insert into transaction_note (transaction_id, note, updated_at) values (7, 'a note', 'x')").update();
        jdbc.sql("insert into savings_goal (account_id, name, target_cents, status, created_at) values (1, 'New bike', 50000, 'active', 'x')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select currency from appearance").query(String.class).single()).isEqualTo("EUR");
        assertThat(jdbc.sql("select amount_cents || currency from balance").query(String.class).single()).isEqualTo("12345EUR");
        assertThat(jdbc.sql("select amount_cents || currency || counterparty_name || raw from transactions where id = 7").query(String.class).single())
                .isEqualTo("-1234EURCorner Groceryraw");
        assertThat(jdbc.sql("select note from transaction_note where transaction_id = 7").query(String.class).single()).isEqualTo("a note");
        assertThat(jdbc.sql("select name || currency from savings_goal").query(String.class).single()).isEqualTo("New bikeEUR");
        assertThat(jdbc.sql("pragma foreign_key_check").query().listOfRows()).isEmpty();
        assertThat(jdbc.sql("select count(*) from sqlite_master where type = 'index' and name = 'transactions_by_account_date'").query(Long.class).single()).isEqualTo(1);
    }
}
