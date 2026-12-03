package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 33 migrates to 34: the notification tables exist, the settings row is there with the include switch off, and no row is lost (issue #318). */
class MigrationV34Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aDatabaseAtVersion33GetsTheSettingsRowWithTheSwitchOffAndKeepsItsData(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("33").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', '2026-03-01T10:00:00Z')")
                .update();
        jdbc.sql("update appearance set theme = 'dark', changed_at = '2026-03-02T10:00:00Z' where id = 1").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from notification_settings").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings where id = 1").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select changed_at from notification_settings where id = 1").query(String.class).optional()).isEmpty();
        for (String table : new String[] {"notification_switches", "notification_sent", "notification_attempts"}) {
            assertThat(jdbc.sql("select count(*) from " + table).query(Long.class).single()).as(table).isZero();
        }
        assertThat(jdbc.sql("select count(*) from account").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select theme from appearance where id = 1").query(String.class).single()).isEqualTo("dark");
    }

    @Test
    void theSettingsTableRefusesASecondRowAndAValueThatIsNotAFlag(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        assertThatThrownBy(() -> jdbc.sql("insert into notification_settings (id) values (2)").update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql("update notification_settings set include_amounts_and_names = 2 where id = 1").update()).isNotNull();
    }

    @Test
    void anEventIsStoredOncePerKindAndSubjectAndAnAttemptHasOnlyAKnownOutcome(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into notification_sent (kind, subject, sent_at) values ('budget_passed', 'budget:1:2026-11', '2026-11-26T12:00:00Z')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into notification_sent (kind, subject, sent_at) values ('budget_passed', 'budget:1:2026-11', '2026-11-27T12:00:00Z')").update())
                .isNotNull();
        jdbc.sql("insert into notification_sent (kind, subject, sent_at) values ('budget_passed', 'budget:1:2026-12', '2026-12-01T12:00:00Z')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into notification_attempts (at, kind, outcome) values ('2026-11-26T12:00:00Z', 'test', 'maybe')").update())
                .isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into notification_switches (kind, enabled, changed_at) values ('budget_passed', 2, '2026-11-26T12:00:00Z')").update())
                .isNotNull();
    }
}
