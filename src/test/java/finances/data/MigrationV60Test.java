package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at an older version keeps every balance row, and none of them is marked as imported (issue #533). */
class MigrationV60Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anOlderBalanceRowKeepsItsValuesAndIsNotMarkedImported(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("58").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Example current', 'private', 'current', 'csv', '2026-01-01T10:00:00Z')").update();
        jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (1, 12345, 'EUR', '2026-01-31', '2026-02-01T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select amount_cents from balance where account_id = 1").query(Long.class).single()).isEqualTo(12345L);
        assertThat(jdbc.sql("select imported from balance where account_id = 1").query(Integer.class).single()).isZero();
        jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (1, 1, 'EUR', '2026-02-01', '2026-02-02T10:00:00Z')").update();
        assertThat(jdbc.sql("select imported from balance where balance_date = '2026-02-01'").query(Integer.class).single()).isZero();
    }
}
