package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 59 (an older backup) migrates with its business fixed costs and fetch records kept and not stamped yet (issue #626). */
class MigrationBusinessFixedCostsSourceTest {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anOlderDatabaseKeepsTheStoredListAndItsFetchesAndTheyAreNotStampedYet(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("59").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into business_fixed_costs_state (id, applied_as_of) values (1, '2026-11-26T06:00:00Z')").update();
        jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due, counterparty) values "
                + "('fc-1', 'Office rent', 100000, 'EUR', 'monthly', '2026-12-01', 'Example Landlord')").update();
        jdbc.sql("insert into business_fixed_costs_fetch (started_at, finished_at, trigger, outcome, as_of, stored) values "
                + "('2026-11-26T06:00:00Z', '2026-11-26T06:00:01Z', 'scheduled', 'ok', '2026-11-26T06:00:00Z', 1)").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(61);
        assertThat(jdbc.sql("select count(*) from business_fixed_cost").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select applied_as_of from business_fixed_costs_state").query(String.class).single()).isEqualTo("2026-11-26T06:00:00Z");
        assertThat(jdbc.sql("select count(*) from business_fixed_costs_state where source_fingerprint is null").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from business_fixed_costs_fetch where source_fingerprint is null").query(Long.class).single()).isEqualTo(1L);
    }
}
