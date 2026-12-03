package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 35 migrates to 36: the goal episode table exists and is empty, and nothing is lost (issue #321). */
class MigrationV36Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void theGoalEpisodeTableExistsAndIsEmptyAndTheOldNotificationDataIsKept(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("35").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into notification_episodes (kind, started_at) values ('forecast_low', '2026-11-26T12:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from notification_goal_episodes").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from notification_episodes").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aGoalHasOneEpisode(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("insert into notification_goal_episodes (goal_id, started_at) values (7, '2026-11-26T12:00:00Z')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into notification_goal_episodes (goal_id, started_at) values (7, '2026-11-27T12:00:00Z')").update())
                .isNotNull();
        jdbc.sql("insert into notification_goal_episodes (goal_id, started_at) values (8, '2026-11-27T12:00:00Z')").update();
    }
}
