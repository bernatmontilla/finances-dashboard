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

/** A database at version 21 migrates to 22 with an empty budget table and keeps its categories; the table's own checks hold (issue #119). */
class MigrationV22Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void versionTwentyOneKeepsItsCategoriesAndGetsAnEmptyBudgetTable(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("21").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        long categories = jdbc.sql("select count(*) from category").query(Long.class).single();
        jdbc.sql("update category set name = 'Groceries (mine)' where name = 'Groceries'").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from budget").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from category").query(Long.class).single()).isEqualTo(categories);
        assertThat(jdbc.sql("select count(*) from category where name = 'Groceries (mine)'").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theTableAcceptsAMonthAndALimitOrARemovalAndRefusesTheRest(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        long groceries = jdbc.sql("select id from category where name = 'Groceries'").query(Long.class).single();
        String insert = "insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, ?, ?, '2026-11-01T10:00:00Z')";

        jdbc.sql(insert).params(groceries, "2026-10", 40000, "EUR").update();
        jdbc.sql(insert).params(groceries, "2026-12", null, "EUR").update();

        assertThatThrownBy(() -> jdbc.sql(insert).params(groceries, "2026-10", 50000, "EUR").update()).as("one row per category and month").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(groceries, "2026-11", 0, "EUR").update()).as("a limit of zero").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(groceries, "2026-11", -1, "EUR").update()).as("a negative limit").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(groceries, "2026-11", 100, "USD").update()).as("another currency").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(groceries, "2026-1", 100, "EUR").update()).as("a month that is not YYYY-MM").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(groceries, "November", 100, "EUR").update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(99999, "2026-11", 100, "EUR").update()).as("a category that is not there").isNotNull();
        assertThat(jdbc.sql("select count(*) from budget").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void aCategoryWithBudgetRowsCannotBeRemovedFromTheDatabase(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        long groceries = jdbc.sql("select id from category where name = 'Groceries'").query(Long.class).single();
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, set_at) values (?, '2026-10', 40000, '2026-11-01T10:00:00Z')")
                .param(groceries).update();

        assertThatThrownBy(() -> jdbc.sql("delete from category where id = ?").param(groceries).update()).isNotNull();
    }
}
