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

/** A database at version 59 migrates to 60 with an empty write-off table and every advance unchanged; the table's keys hold (issue #517). Fictional data only. */
class MigrationV60Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anAdvanceIsUnchangedAndTheWriteOffTableIsEmptyAndRefusesAnUnknownAdvanceOrCategoryAndASecondRow(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("59").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -9000, 'Corner Grocery', 'dinner', 'booked', "
                + "'csv', 'f7', 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (7, -9000, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into split_advance (id, transaction_id, position, amount_cents, person) values (1, 7, 1, -3000, 'Robin Example')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from advance_writeoff").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select person from split_advance where id = 1").query(String.class).single()).isEqualTo("Robin Example");
        long category = jdbc.sql("select id from category limit 1").query(Long.class).single();
        jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (1, ?, '2026-12-01T10:00:00Z')").param(category).update();
        assertThatThrownBy(() -> jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (1, ?, '2026-12-02T10:00:00Z')")
                .param(category).update()).as("one write-off per advance").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (99, ?, '2026-12-02T10:00:00Z')")
                .param(category).update()).as("an unknown advance").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("delete from category where id = ?").param(category).update()).as("a category in use").isNotNull();
    }
}
