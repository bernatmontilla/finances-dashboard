package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 36 migrates to 37: the settings row gets the digest on Sunday at 19:00 and nothing that was there changes (issue #322). */
class MigrationV37Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void theExistingSettingsRowGetsSundayEveningAndKeepsItsValues(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("36").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update notification_settings set include_amounts_and_names = 1, free_to_spend_below_cents = 2500, changed_at = '2026-11-01T10:00:00Z' where id = 1")
                .update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select digest_day from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(7);
        assertThat(jdbc.sql("select digest_time from notification_settings where id = 1").query(String.class).single()).isEqualTo("19:00");
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(2500L);
        assertThat(jdbc.sql("select changed_at from notification_settings where id = 1").query(String.class).single()).isEqualTo("2026-11-01T10:00:00Z");
    }

    @Test
    void theDigestDayIsOneToSeven(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("update notification_settings set digest_day = 1 where id = 1").update();
        jdbc.sql("update notification_settings set digest_day = 7 where id = 1").update();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set digest_day = 0 where id = 1").update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set digest_day = 8 where id = 1").update()).isNotNull();
    }
}
