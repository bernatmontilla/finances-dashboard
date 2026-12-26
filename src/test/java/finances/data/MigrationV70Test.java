package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.settings.BusinessInNetWorth;
import finances.settings.Theme;
import finances.settings.ThemeService;
import java.nio.file.Path;
import java.time.Clock;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 69 (an older backup) migrates to 70 with its theme kept and the default for how the business counts in net worth. */
class MigrationV70Test {

    @TempDir
    Path folder;

    @Test
    void anOlderDatabaseGetsTheDefaultAndOnlyAKnownChoiceIsStored() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("69").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        ThemeService themes = new ThemeService(jdbc, Clock.systemUTC());
        themes.set(Theme.DARK);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("70").load().migrate();

        BusinessInNetWorth business = new BusinessInNetWorth(jdbc);
        assertThat(business.choice()).isEqualTo(BusinessInNetWorth.Choice.AVAILABLE);
        for (BusinessInNetWorth.Choice choice : BusinessInNetWorth.Choice.values()) {
            business.choose(choice);
            assertThat(business.choice()).isEqualTo(choice);
        }
        assertThat(themes.current()).isEqualTo(Theme.DARK);
        assertThatThrownBy(() -> jdbc.sql("update appearance set net_worth_business = 'some' where id = 1").update()).hasMessageContaining("CHECK");
    }
}
