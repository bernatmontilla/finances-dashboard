package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 46 (an older backup) migrates to 47 with the search text empty and nothing else changed (issue #135). */
class MigrationV47Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aVersion46DatabaseGetsAnEmptySearchTextAndKeepsItsTransactions(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("46").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'csv', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "reference, fingerprint, raw, first_seen_at, last_seen_at) values (1, 1, '2026-06-02', -1234, 'Caf\u00e9 Voorbeeld', "
                + "'Invoice', 'booked', 'csv', 'M1', 'f1', 'raw line', '2026-06-03T10:00:00Z', '2026-06-03T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(47);
        assertThat(jdbc.sql("select count(*) from transactions where search_text is null").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select counterparty_name from transactions where reference = 'M1'").query(String.class).single()).isEqualTo("Café Voorbeeld");
        assertThat(jdbc.sql("select amount_cents from transactions where reference = 'M1'").query(Long.class).single()).isEqualTo(-1234L);
    }
}
