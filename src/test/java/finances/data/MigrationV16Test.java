package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 15 migrates to 16 with an empty review-skip table and every choice and rule column unchanged. Fictional data only. */
class MigrationV16Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void versionFifteenRowsKeepTheirHandChoicesAndRuleColumnsAndTheSkipTableIsEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("15").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into category_rule (id, position, counterparty, category_id, updated_at) values (1, 1, 'corner grocery', 1, "
                + "'2026-06-01T10:00:00Z')").update();
        String insert = "insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at, clean_counterparty, clean_description, clean_version, rule_category_id, rule_id, "
                + "rules_checked) values (%d, 1, '2026-06-15', -1101, '%s', 'groceries', 'booked', 'csv', 'f%d', 'raw line', "
                + "'2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z', '%s', 'groceries', 1, %s, %s, 1)";
        jdbc.sql(insert.formatted(7, "Corner Grocery", 7, "Corner Grocery", "1", "1")).update();
        jdbc.sql(insert.formatted(8, "Example Gym", 8, "Example Gym", "null", "null")).update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (8, 2, '2026-06-17T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isZero();
        var ruled = jdbc.sql("select * from transactions where id = 7").query().singleRow();
        assertThat(ruled.get("rule_category_id")).isEqualTo(1);
        assertThat(ruled.get("rule_id")).isEqualTo(1);
        assertThat(ruled.get("rules_checked")).isEqualTo(1);
        var hand = jdbc.sql("select * from transactions where id = 8").query().singleRow();
        assertThat(hand.get("rule_category_id")).isNull();
        assertThat(jdbc.sql("select category_id from transaction_category where transaction_id = 8").query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).isEqualTo(1);
        // A skip mark follows the transaction it belongs to.
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (8, '2026-06-18T10:00:00Z')").update();
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isEqualTo(1);
    }
}
