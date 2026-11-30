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

/** A database at version 18 migrates to 19 with empty income tables and the two kinds of source kept apart. Fictional data only. */
class MigrationV19Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static void insertAccountAndTransaction(JdbcClient jdbc) {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', 100000, 'Example Client BV', 'pay', 'booked', "
                + "'csv', 'f7', 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
    }

    @Test
    void versionEighteenRowsAreUnchangedAndTheIncomeTablesAreEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("18").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        insertAccountAndTransaction(jdbc);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        for (String table : new String[] {"income_source", "income_expected", "income_choice"}) {
            assertThat(jdbc.sql("select count(*) from " + table).query(Long.class).single()).as(table).isZero();
        }
        assertThat(jdbc.sql("select amount_cents from transactions where id = 7").query(Long.class).single()).isEqualTo(100000);
    }

    @Test
    void theCheckConstraintsKeepTheTwoKindsApart(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("insert into income_source (name, kind, amount_cents, rhythm, first_due, created_at) values ('Subsidy', 'repeating', 100000, "
                + "'monthly', '2026-01-15', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into income_source (name, kind, created_at) values ('Pay', 'irregular', '2026-06-01T10:00:00Z')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into income_source (name, kind, rhythm, created_at) values ('Pay', 'irregular', 'monthly', "
                + "'2026-06-01T10:00:00Z')").update()).as("an irregular source with a rhythm").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into income_source (name, kind, rhythm, first_due, created_at) values ('Subsidy', "
                + "'repeating', 'monthly', '2026-01-15', '2026-06-01T10:00:00Z')").update()).as("a repeating source without an amount")
                .isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into income_source (name, kind, amount_cents, rhythm, first_due, created_at) values ('X', "
                + "'repeating', 0, 'monthly', '2026-01-15', '2026-06-01T10:00:00Z')").update()).as("a zero amount").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into income_source (name, kind, created_at) values ('  ', 'irregular', "
                + "'2026-06-01T10:00:00Z')").update()).as("a blank name").isNotNull();
    }

    @Test
    void expectedAmountsAndChoicesGoWithTheirSourceAndAreChecked(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        insertAccountAndTransaction(jdbc);
        jdbc.sql("insert into income_source (id, name, kind, created_at) values (1, 'Pay', 'irregular', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into income_expected (source_id, month, amount_cents, set_at) values (1, '2026-06', 123456, '2026-06-01T10:00:00Z')")
                .update();
        jdbc.sql("insert into income_choice (transaction_id, source_id, month, chosen_at) values (7, 1, '2026-06', '2026-06-17T10:00:00Z')")
                .update();

        assertThatThrownBy(() -> jdbc.sql("insert into income_expected (source_id, month, amount_cents, set_at) values (1, '2026-07', 0, "
                + "'2026-06-01T10:00:00Z')").update()).as("a zero expected amount").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into income_expected (source_id, month, amount_cents, set_at) values (1, '26-7', 5, "
                + "'2026-06-01T10:00:00Z')").update()).as("a month that is not YYYY-MM").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("update income_choice set month = null where transaction_id = 7").update())
                .as("a choice of a source needs its month").isNotNull();

        jdbc.sql("delete from income_source where id = 1").update();

        assertThat(jdbc.sql("select count(*) from income_expected").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from income_choice").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isEqualTo(1);
    }
}
