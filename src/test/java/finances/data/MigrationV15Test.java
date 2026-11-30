package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 14 migrates to 15 with the starter categories and every transaction uncategorised. Fictional data only. */
class MigrationV15Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aNewDatabaseHasTheThirteenStarterCategoriesWithTheirScopes(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        List<String> categories = jdbc.sql("select name || ':' || coalesce(scope, 'both') from category order by id").query(String.class).list();

        assertThat(categories).containsExactly("Groceries:private", "Housing:private", "Energy:private", "Health:private", "Shopping:private",
                "Eating out:both", "Insurance:both", "Telecom:both", "Transport:both", "Subscriptions:both", "Income:both", "Taxes:both",
                "Business costs:business");
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isZero();
    }

    @Test
    void transactionsFromVersion14AreUncategorisedAndUncheckedAndKeepEverythingElse(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("14").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at, clean_counterparty, clean_description, clean_version) "
                + "values (7, 1, '2026-06-15', -1101, 'Corner Grocery', 'groceries', 'booked', 'csv', 'f', 'raw line', "
                + "'2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z', 'Corner Grocery', 'groceries', 1)").update();
        jdbc.sql("insert into transaction_note (transaction_id, note, updated_at) values (7, 'my note', '2026-06-16T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        var row = jdbc.sql("select * from transactions where id = 7").query().singleRow();
        assertThat(row.get("rule_category_id")).isNull();
        assertThat(row.get("rule_id")).isNull();
        assertThat(row.get("rules_checked")).isEqualTo(0);
        assertThat(row.get("clean_counterparty")).isEqualTo("Corner Grocery");
        assertThat(row.get("amount_cents")).isEqualTo(-1101);
        assertThat(jdbc.sql("select note from transaction_note where transaction_id = 7").query(String.class).single()).isEqualTo("my note");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from category").query(Long.class).single()).isEqualTo(13);
    }
}
