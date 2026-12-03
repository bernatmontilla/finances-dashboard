package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 31 migrates to 32: fixed costs may carry a category, and the ones that exist keep none (issue #194). */
class MigrationV32Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static void migrateTo(SQLiteDataSource dataSource, String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target(target).load().migrate();
    }

    @Test
    void everyExistingFixedCostKeepsNoCategoryAndNothingElseChanges(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        migrateTo(dataSource, "31");
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into fixed_cost (id, name, scope, amount_cents, rhythm, first_due, created_at) values "
                + "(1, 'Example Telecom', 'private', 2500, 'monthly', '2026-01-05', '2026-01-01T10:00:00Z'), "
                + "(2, 'Example Insurance', 'business', 4000, 'yearly', '2026-02-01', '2026-01-01T10:00:00Z')").update();

        migrateTo(dataSource, "32");

        assertThat(jdbc.sql("select count(*) from fixed_cost where category_id is null").query(Long.class).single()).isEqualTo(2L);
        assertThat(jdbc.sql("select name || ':' || scope || ':' || amount_cents || ':' || rhythm || ':' || first_due from fixed_cost order by id")
                .query(String.class).list())
                .containsExactly("Example Telecom:private:2500:monthly:2026-01-05", "Example Insurance:business:4000:yearly:2026-02-01");
    }

    @Test
    void aFixedCostCanPointAtACategoryAndOnlyAtOneThatExists(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        migrateTo(dataSource, "32");
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into category (id, name, scope, created_at) values (500, 'Phone', 'private', '2026-01-01T10:00:00Z')").update();
        jdbc.sql("insert into fixed_cost (id, name, scope, amount_cents, rhythm, first_due, created_at, category_id) values "
                + "(1, 'Example Telecom', 'private', 2500, 'monthly', '2026-01-05', '2026-01-01T10:00:00Z', 500)").update();

        assertThat(jdbc.sql("select category_id from fixed_cost where id = 1").query(Long.class).single()).isEqualTo(500L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql(
                "update fixed_cost set category_id = 99 where id = 1").update()).isInstanceOf(RuntimeException.class);
    }
}
