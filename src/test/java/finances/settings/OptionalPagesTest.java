package finances.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.settings.OptionalPages.Choice;
import finances.settings.OptionalPages.Shown;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** Which saving and budget pages are shown (issue #846), on a real, migrated SQLite file and without the web layer. Fictional data only. */
class OptionalPagesTest {

    @TempDir
    Path folder;

    private JdbcClient jdbc;
    private OptionalPages pages;

    @BeforeEach
    void open() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        pages = new OptionalPages(jdbc);
    }

    @Test
    void aFreshDatabaseShowsNoneOfThemAndTheChoiceIsOnlyTheUsedOnes() {
        assertThat(pages.choice()).isEqualTo(Choice.USED);
        assertThat(pages.shown()).isEqualTo(new Shown(false, false, false, false, false));
    }

    @Test
    void aBudgetShowsBudgetsOnly() {
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (1, '2026-06', 40000, 'EUR', '2026-06-01T10:00:00Z')").update();

        assertThat(pages.shown()).isEqualTo(new Shown(true, false, false, false, false));
    }

    @Test
    void theChoiceAllShowsEveryOneAndGoingBackHidesTheUnusedOnesAgain() {
        pages.choose(Choice.ALL);
        assertThat(pages.shown()).isEqualTo(Shown.ALL);
        assertThat(pages.shown().everything()).isTrue();

        pages.choose(Choice.USED);
        assertThat(pages.shown().everything()).isFalse();
    }

    @Test
    void savingTheThemeKeepsTheChoiceAndTheOtherWayRound() {
        ThemeService themes = new ThemeService(jdbc, java.time.Clock.systemUTC());
        pages.choose(Choice.ALL);
        themes.set(Theme.DARK);
        assertThat(pages.choice()).isEqualTo(Choice.ALL);
        pages.choose(Choice.USED);
        assertThat(themes.current()).isEqualTo(Theme.DARK);
    }

    @Test
    void theDatabaseRefusesAnyOtherValue() {
        assertThatThrownBy(() -> jdbc.sql("update appearance set menu_pages = 'some' where id = 1").update()).hasMessageContaining("CHECK");
        assertThat(Choice.of("some")).isEmpty();
        assertThat(Choice.of(null)).isEmpty();
    }
}
