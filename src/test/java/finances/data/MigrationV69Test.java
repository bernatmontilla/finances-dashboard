package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import finances.settings.SetupListService;
import finances.settings.Theme;
import finances.settings.ThemeService;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 67 (an older backup) migrates to 69 with its theme kept and the setup list not hidden; hiding it is one moment beside the theme. */
class MigrationV69Test {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path folder;

    @Test
    void theThemeStaysAndTheListCanBeHiddenAndShownAgain() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("67").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        ThemeService themes = new ThemeService(jdbc, NOW);
        themes.set(Theme.DARK);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("69").load().migrate();

        SetupListService list = new SetupListService(jdbc, NOW);
        assertThat(themes.current()).isEqualTo(Theme.DARK);
        assertThat(list.hiddenAt()).isEmpty();
        list.hide();
        new SetupListService(jdbc, Clock.offset(NOW, java.time.Duration.ofDays(1))).hide();
        assertThat(list.hiddenAt()).as("hiding it again keeps the first moment").contains(NOW.instant());
        list.show();
        assertThat(list.hiddenAt()).isEmpty();
        assertThat(themes.current()).isEqualTo(Theme.DARK);
    }
}
