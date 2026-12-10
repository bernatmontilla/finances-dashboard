package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at an older version keeps its balances and gets an empty table of removed imported days (issue #534). */
class MigrationV64Test {

    @Test
    void anOlderDatabaseKeepsItsBalancesAndGetsAnEmptyTable(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("63").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Example current', 'private', 'current', 'csv', '2026-01-01T10:00:00Z')").update();
        jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at, imported) values (1, 12345, 'EUR', '2026-01-31', '2026-02-01T10:00:00Z', 1)").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from balance where account_id = 1 and imported = 1").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from balance_import_removal").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(64);
    }
}
