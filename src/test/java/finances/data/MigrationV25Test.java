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

/** A database at version 24 migrates to 25 with an empty list of "no category" choices and no changed row (issue #144). */
class MigrationV25Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void versionTwentyFourKeepsEveryChoiceAndRuleColumnAndGetsAnEmptyTable(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("24").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', "
                + "'2026-03-01T10:00:00Z')").update();
        String insert = "insert into transactions (id, account_id, booking_date, amount_cents, status, source, fingerprint, occurrence, raw, "
                + "first_seen_at, last_seen_at, rule_category_id, rules_checked) values (?, 1, '2026-03-10', -10000, 'booked', 'csv', ?, 1, 'raw', "
                + "'2026-03-11T10:00:00Z', '2026-03-11T10:00:00Z', ?, 1)";
        long category = jdbc.sql("select min(id) from category").query(Long.class).single();
        jdbc.sql(insert).params(1, "f1", category).update();
        jdbc.sql(insert).params(2, "f2", null).update();
        jdbc.sql(insert).params(3, "f3", null).update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (2, ?, '2026-03-12T10:00:00Z')").param(category).update();
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (3, '2026-03-12T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select rule_category_id from transactions where id = 1").query(Long.class).single()).isEqualTo(category);
        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void aChoiceIsOneRowPerTransactionOfARealTransaction(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        assertThatThrownBy(() -> jdbc.sql("insert into transaction_no_category (transaction_id, set_at) values (999, '2026-03-12T10:00:00Z')").update())
                .as("a transaction that exists").isNotNull();
    }
}
