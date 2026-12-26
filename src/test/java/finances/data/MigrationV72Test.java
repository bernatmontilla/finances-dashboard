package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database from before the choice of a language stays in English and keeps its other choices (docs/decisions/languages.md). */
class MigrationV72Test {

    @Test
    void anOlderDatabaseIsInEnglish(@TempDir Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("70").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update appearance set theme = 'dark', currency = 'USD'").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select theme || currency || language from appearance").query(String.class).single()).isEqualTo("darkUSDen");
        assertThat(jdbc.sql("select name from category order by id limit 1").query(String.class).single()).isEqualTo("Groceries");
    }
}
