package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 34 migrates to 35: the settings row gets the threshold 0, the episode table exists and is empty, and nothing is lost (issue #320). */
class MigrationV35Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void theExistingSettingsRowGetsThresholdZeroAndKeepsItsValues(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("34").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update notification_settings set include_amounts_and_names = 1, changed_at = '2026-11-01T10:00:00Z' where id = 1").update();
        jdbc.sql("insert into notification_switches (kind, enabled, changed_at) values ('budget_passed', 0, '2026-11-02T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select changed_at from notification_settings where id = 1").query(String.class).single()).isEqualTo("2026-11-01T10:00:00Z");
        assertThat(jdbc.sql("select count(*) from notification_switches").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from notification_episodes").query(Long.class).single()).isZero();
    }

    @Test
    void theThresholdIsBetweenZeroAndOneMillionEuroAndAnEpisodeIsOnePerKind(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("update notification_settings set free_to_spend_below_cents = 100000000 where id = 1").update();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set free_to_spend_below_cents = 100000001 where id = 1").update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set free_to_spend_below_cents = -1 where id = 1").update()).isNotNull();
        jdbc.sql("insert into notification_episodes (kind, started_at) values ('forecast_low', '2026-11-26T12:00:00Z')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into notification_episodes (kind, started_at) values ('forecast_low', '2026-11-27T12:00:00Z')").update())
                .isNotNull();
    }
}
