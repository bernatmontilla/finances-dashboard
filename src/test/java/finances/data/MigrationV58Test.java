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

/** A database at version 57 migrates to 58 with an empty write-off table and its advances unchanged; the checks of the table hold (issue #517). Fictional data only. */
class MigrationV58Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static void seedAdvance(JdbcClient jdbc) {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -9000, 'Corner Grocery', 'dinner', 'booked', "
                + "'csv', 'f7', 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (7, -9000, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into split_advance (id, transaction_id, position, amount_cents, person) values (1, 7, 1, -3000, 'Robin Example')").update();
    }

    @Test
    void versionFiftySevenRowsAreUnchangedAndTheWriteOffTableIsEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("57").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        seedAdvance(jdbc);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from advance_write_off").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select person from split_advance where id = 1").query(String.class).single()).isEqualTo("Robin Example");
        assertThat(jdbc.sql("select amount_cents from transaction_split where transaction_id = 7").query(Long.class).single()).isEqualTo(-9000);
    }

    @Test
    void theChecksRefuseAZeroAmountAnUnknownAdvanceAnUnknownCategoryAndASecondWriteOffOfTheSameAdvance(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        seedAdvance(jdbc);
        long category = jdbc.sql("select min(id) from category").query(Long.class).single();
        String insert = "insert into advance_write_off (advance_id, category_id, amount_cents, written_off_at) values (?, ?, ?, '2026-07-01T08:00:00Z')";

        assertThatThrownBy(() -> jdbc.sql(insert).params(1, category, 0).update()).as("an amount of zero").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(1, category, -5).update()).as("a negative amount").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(99, category, 100).update()).as("no such advance").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(1, 987654, 100).update()).as("no such category").isNotNull();
        assertThat(jdbc.sql(insert).params(1, category, 3000).update()).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql(insert).params(1, category, 100).update()).as("one write-off per advance").isNotNull();
    }
}
