package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 39 migrates to 40: the settings row gets the Business available threshold at zero and nothing that was there changes (issue #439). */
class MigrationV40Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void theExistingSettingsRowGetsAThresholdOfZeroAndKeepsItsValues(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("39").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update notification_settings set include_amounts_and_names = 1, free_to_spend_below_cents = 2500, digest_day = 3, changed_at = '2026-11-01T10:00:00Z' where id = 1")
                .update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select business_available_below_cents from notification_settings where id = 1").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(2500L);
        assertThat(jdbc.sql("select digest_day from notification_settings where id = 1").query(Integer.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("select changed_at from notification_settings where id = 1").query(String.class).single()).isEqualTo("2026-11-01T10:00:00Z");
    }

    @Test
    void theThresholdIsFromZeroToOneMillionEuro(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("update notification_settings set business_available_below_cents = 100000000 where id = 1").update();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set business_available_below_cents = 100000001 where id = 1").update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set business_available_below_cents = -1 where id = 1").update()).isNotNull();
    }
}
