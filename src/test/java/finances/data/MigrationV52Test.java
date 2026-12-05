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

/** A database at version 47 (an older backup) migrates to 52 with no income pauses and its income sources unchanged; a source has one open pause at most (issue #168). */
class MigrationV52Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anOlderDatabaseGetsAnEmptyPauseTableAndKeepsItsIncomeSources(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("47").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into income_source (id, name, kind, amount_cents, rhythm, first_due, created_at) values (101, 'Allowance', 'repeating', 12345, "
                + "'monthly', '2026-01-01', '2026-01-01T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(52);
        assertThat(jdbc.sql("select count(*) from income_pause").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select amount_cents from income_source where id = 101").query(Long.class).single()).isEqualTo(12345L);

        jdbc.sql("insert into income_pause (source_id, from_month, created_at) values (101, '2026-03', '2026-03-05T10:00:00Z')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into income_pause (source_id, from_month, created_at) values (101, '2026-05', '2026-05-05T10:00:00Z')").update())
                .hasMessageContaining("UNIQUE");
    }
}
