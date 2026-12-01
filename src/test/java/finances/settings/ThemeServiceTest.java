package finances.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** The theme setting (issue #305) on a real, migrated SQLite file, without the web layer. */
class ThemeServiceTest {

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
    void aFreshDatabaseFollowsTheSystemAndHasNoSaveMoment() {
        ThemeService themes = new ThemeService(open(), NOW);

        assertThat(themes.current()).isEqualTo(Theme.SYSTEM);
        assertThat(themes.stored()).isEqualTo(new ThemeService.Stored(Theme.SYSTEM, null));
    }

    @Test
    void eachThemeCanBeSavedAndTheMomentIsStampedInUtc() {
        ThemeService themes = new ThemeService(open(), NOW);
        for (Theme theme : Theme.values()) {
            themes.set(theme);

            assertThat(themes.current()).isEqualTo(theme);
            assertThat(themes.stored().changedAt()).isEqualTo(Instant.parse("2026-06-15T10:00:00Z"));
        }
    }

    @Test
    void aChoiceIsKeptByANewInstanceOnTheSameDatabaseAsAfterARestart() {
        JdbcClient jdbc = open();
        new ThemeService(jdbc, NOW).set(Theme.DARK);

        assertThat(new ThemeService(jdbc, NOW).current()).isEqualTo(Theme.DARK);
        assertThat(new ThemeService(open(), NOW).current()).as("migrating an up-to-date database again keeps it").isEqualTo(Theme.DARK);
    }

    @Test
    void theDatabaseRefusesAnyOtherValueAndASecondRow() {
        JdbcClient jdbc = open();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("update appearance set theme = 'blue' where id = 1").update())
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("insert into appearance (id, theme) values (2, 'dark')").update())
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void aPostedValueIsOnlyAcceptedWhenItIsExactlyOneOfTheThree() {
        assertThat(Theme.of("system")).contains(Theme.SYSTEM);
        assertThat(Theme.of("light")).contains(Theme.LIGHT);
        assertThat(Theme.of("dark")).contains(Theme.DARK);
        assertThat(Theme.of("Dark")).isEmpty();
        assertThat(Theme.of("blue")).isEmpty();
        assertThat(Theme.of("")).isEmpty();
        assertThat(Theme.of(null)).isEmpty();
    }
}
