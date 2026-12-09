package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 57 migrates to 58: the daily Private free to spend table is added empty and nothing that was there changes (issue #601). */
class MigrationV58Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aVersion57DatabaseKeepsItsRowsAndTheNewTableIsEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("57").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Everyday', 'private', 'current', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into business_available_day values ('2026-12-01', 1234500, 30000, 0, '2026-12-01T05:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from account").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from business_available_day").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from private_free_day").query(Integer.class).single()).isZero();
    }

    @Test
    void theTableHoldsOneRowPerDayAndRefusesWhatTheRulesRefuse(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into private_free_day values ('2026-12-01', 123456, 30000, 0, '2026-12-01T05:00:00Z')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into private_free_day values ('2026-12-01', 1, 0, 0, 'x')").update()).as("one row per day").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into private_free_day values ('2026-12-02', 1, -1, 0, 'x')").update()).as("reserved is never negative").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into private_free_day values ('2026-12-02', 1, 0, 2, 'x')").update()).as("stale is 0 or 1").isNotNull();
        jdbc.sql("insert into private_free_day values ('2026-12-02', -5000, 0, 1, 'x')").update();
        assertThat(jdbc.sql("select count(*) from private_free_day").query(Integer.class).single()).isEqualTo(2);
    }
}
