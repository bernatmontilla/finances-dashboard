package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** The inbox start date (issue #309) on a real, migrated SQLite file, without the web layer. */
class InboxStartServiceTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path folder;

    private JdbcClient open() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        return JdbcClient.create(dataSource);
    }

    @Test
    void aFreshDatabaseStartsOnTheFirstDayOfThePreviousMonthWithNoSaveMoment() {
        InboxStartService service = new InboxStartService(open(), NOW);
        LocalDate expected = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).minusMonths(1);

        // The migration reads the real clock; a run across midnight on the last day of a month could differ by one day.
        assertThat(service.start()).isBetween(expected.minusMonths(1), expected.plusMonths(1));
        assertThat(service.start().getDayOfMonth()).isEqualTo(1);
        assertThat(service.stored().changedAt()).isNull();
    }

    @Test
    void aSavedDateIsStampedInUtcAndKeptByANewInstanceAndByMigratingAgain() {
        JdbcClient jdbc = open();
        new InboxStartService(jdbc, NOW).set(LocalDate.of(2026, 1, 1));

        assertThat(new InboxStartService(jdbc, NOW).stored())
                .isEqualTo(new InboxStartService.Stored(LocalDate.of(2026, 1, 1), Instant.parse("2026-06-15T10:00:00Z")));
        assertThat(new InboxStartService(open(), NOW).start()).as("migrating an up-to-date database again keeps it").isEqualTo(LocalDate.of(2026, 1, 1));
    }
}
