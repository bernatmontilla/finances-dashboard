package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 47 (an older backup) migrates to 51 with the forecast threshold empty and nothing else changed (issue #210). */
class MigrationV51Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anOlderDatabaseGetsNoForecastThresholdAndKeepsItsSettings(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("47").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update notification_settings set include_amounts_and_names = 1 where id = 1").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(51);
        assertThat(jdbc.sql("select count(*) from notification_settings where id = 1 and forecast_warn_below_cents is null").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
    }
}
