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

/** A database at version 42 migrates to 45 with an empty table for parts without a category and every split unchanged; the checks hold (issue #258). Fictional data only. */
class MigrationV45Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static void seed(JdbcClient jdbc) {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -9000, 'Corner Grocery', 'dinner', 'booked', "
                + "'csv', 'f7', 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
    }

    @Test
    void versionFortyTwoRowsAreUnchangedAndTheNewTableIsEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("42").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        seed(jdbc);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (7, -9000, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (7, 1, -4500, 1)").update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (7, 2, -4500, 2)").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select amount_cents from transaction_split where transaction_id = 7").query(Long.class).single()).isEqualTo(-9000);
    }

    @Test
    void theChecksRefuseAZeroAmountAPositionOfZeroADuplicatePositionALongNoteAndAPartWithoutASplit(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        seed(jdbc);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (7, -9000, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents, note) values (7, 1, -3000, 'cash')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents) values (7, 2, 0)").update())
                .as("an amount of 0").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents) values (7, 0, -100)").update())
                .as("position 0").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents) values (7, 1, -100)").update())
                .as("the same position twice").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents, note) values (7, 2, -100, ?)")
                .param("x".repeat(201)).update()).as("a note of 201 characters").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents, note) values (7, 2, -100, '')").update())
                .as("an empty note").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents) values (8, 1, -100)").update())
                .as("a part of a transaction that has no split").isNotNull();
        jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents, note) values (7, 2, 3000, ?)").param("x".repeat(200)).update();
        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isEqualTo(2);
    }
}
