package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 55 migrates to 56 with no stored name and its income sources unchanged; the stored name is one non-blank value (issue #623). */
class MigrationV56Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anOlderDatabaseGetsAnEmptyTableAndKeepsItsIncomeSources(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("55").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into income_source (id, name, kind, builtin, created_at) values (7, 'Company card', 'irregular', 'business_paid', "
                + "'2026-01-01T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single())
                .isEqualTo(NewestMigration.version()).isGreaterThanOrEqualTo(56);
        assertThat(jdbc.sql("select count(*) from business_paid_name").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select name from income_source where id = 7").query(String.class).single()).isEqualTo("Company card");
    }

    @Test
    void theTableHoldsOneRowWithANameThatIsNotBlank(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into business_paid_name (id, name, changed_at) values (1, 'Company card', '2026-03-05T10:00:00Z')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into business_paid_name (id, name, changed_at) values (2, 'Other', '2026-03-05T10:00:00Z')").update())
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.sql("update business_paid_name set name = '  ' where id = 1").update()).isInstanceOf(RuntimeException.class);
    }
}
