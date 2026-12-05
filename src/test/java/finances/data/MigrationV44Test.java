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

/** A database at version 42 (an older backup) migrates to 44 with the three income proposal tables empty and nothing else changed (issue #167). */
class MigrationV44Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aVersion42DatabaseGetsEmptyTablesAndKeepsItsIncomeSources(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("42").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into income_source (name, kind, amount_cents, rhythm, first_due, counterparty_name, created_at) values "
                + "('Contract', 'repeating', 10000, 'monthly', '2026-06-25', 'Example Client BV', '2026-06-01T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        for (String table : new String[] {"income_proposal", "income_proposal_charge", "income_rejection"}) {
            assertThat(jdbc.sql("select count(*) from " + table).query(Integer.class).single()).as(table).isZero();
        }
        assertThat(jdbc.sql("select name from income_source where counterparty_name = 'Example Client BV'").query(String.class).single())
                .isEqualTo("Contract");
    }

    @Test
    void anAmountMustBePositiveARhythmOneOfTheFiveAndTheCurrencyEuro(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        String insert = "insert into income_proposal (group_key, name, name_key, amount_cents, currency, rhythm, first_due, latest_booked, detected_at) "
                + "values ('k', 'Example Client BV', 'example client bv', %s, '%s', '%s', '2026-12-02', '2026-12-02', '2026-12-03T10:00:00Z')";

        assertThatThrownBy(() -> jdbc.sql(insert.formatted(0, "EUR", "monthly")).update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert.formatted(100, "USD", "monthly")).update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert.formatted(100, "EUR", "weekly")).update()).isNotNull();
        assertThat(jdbc.sql(insert.formatted(100, "EUR", "monthly")).update()).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("insert into income_rejection (name_key, name, amount_cents, rejected_at) values ('k', 'n', -1, 'x')")
                .update()).isNotNull();
    }
}
