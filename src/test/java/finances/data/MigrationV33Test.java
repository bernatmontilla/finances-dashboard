package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 32 migrates to 33: the inbox start date exists, defaults to the first day of the previous month and changes no row (issue #309). */
class MigrationV33Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aDatabaseAtVersion32GetsOneRowStartingOnTheFirstDayOfThePreviousMonthAndKeepsItsData(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("32").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', '2026-03-01T10:00:00Z')")
                .update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        LocalDate expected = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).minusMonths(1);
        assertThat(jdbc.sql("select count(*) from review_inbox_start").query(Long.class).single()).isEqualTo(1);
        assertThat(LocalDate.parse(jdbc.sql("select start_date from review_inbox_start where id = 1").query(String.class).single()))
                .isBetween(expected.minusDays(31), expected.plusDays(31)).matches(d -> d.getDayOfMonth() == 1);
        assertThat(jdbc.sql("select changed_at from review_inbox_start where id = 1").query(String.class).optional()).isEmpty();
        assertThat(jdbc.sql("select count(*) from account").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theTableRefusesASecondRow(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        assertThatThrownBy(() -> jdbc.sql("insert into review_inbox_start (id, start_date) values (2, '2026-01-01')").update()).isNotNull();
    }
}
