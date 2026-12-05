package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 55 (an older backup) migrates with every after-tax value and reserved line kept, and the values not stamped yet (issue #45). */
class MigrationV56Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anOlderDatabaseKeepsItsAfterTaxValuesAndTheirLinesAndTheyAreNotStampedYet(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("55").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into after_tax_value (id, received_at, as_of, available_cents, gross_balance_cents, mismatch) values "
                + "(1, '2026-01-02T10:00:00Z', '2026-01-02T09:00:00Z', 123456, 200000, 0), (2, '2026-01-03T10:00:00Z', '2026-01-03T09:00:00Z', 100000, null, 0)").update();
        jdbc.sql("insert into after_tax_reserved (value_id, position, label, amount_cents) values (1, 0, 'VAT', 42000)").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(56);
        assertThat(jdbc.sql("select count(*) from after_tax_value").query(Long.class).single()).isEqualTo(2L);
        assertThat(jdbc.sql("select available_cents from after_tax_value where id = 1").query(Long.class).single()).isEqualTo(123456L);
        assertThat(jdbc.sql("select count(*) from after_tax_reserved").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from after_tax_value where source_fingerprint is null").query(Long.class).single()).isEqualTo(2L);
    }
}
