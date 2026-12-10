package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 62 migrates to 63 with every fixed cost unmarked and unchanged (issue #482). Fictional data only. */
class MigrationV63Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void everyExistingFixedCostIsNotMarkedAndEveryOtherColumnStays(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("62").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into fixed_cost (id, name, scope, amount_cents, rhythm, first_due, counterparty_name, created_at) "
                + "values (3, 'Example Gym', 'private', 2500, 'monthly', '2026-01-01', 'Example Gym', '2026-01-01T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(63);
        assertThat(jdbc.sql("select transfer_by_hand from fixed_cost where id = 3").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select name || '/' || amount_cents || '/' || counterparty_name from fixed_cost where id = 3").query(String.class).single())
                .isEqualTo("Example Gym/2500/Example Gym");
    }

    @Test
    void theMarkIsZeroOrOne(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        assertThatThrownBy(() -> jdbc.sql("insert into fixed_cost (name, scope, amount_cents, rhythm, first_due, created_at, transfer_by_hand) "
                + "values ('Example Gym', 'private', 2500, 'monthly', '2026-01-01', '2026-01-01T10:00:00Z', 2)").update())
                .isInstanceOf(Exception.class);
    }
}
