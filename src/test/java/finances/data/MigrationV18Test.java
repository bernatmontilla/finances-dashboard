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

/** A database at version 17 migrates to 18 with empty split tables and every transaction, choice and rule unchanged. Fictional data only. */
class MigrationV18Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void versionSeventeenRowsAreUnchangedAndTheSplitTablesAreEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("17").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -10000, 'Corner Grocery', 'groceries', 'booked', "
                + "'csv', 'f7', 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (7, 1, '2026-06-17T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from transaction_split").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select amount_cents from transactions where id = 7").query(Long.class).single()).isEqualTo(-10000);
        assertThat(jdbc.sql("select category_id from transaction_category where transaction_id = 7").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void thePartsFollowTheirSplitAndThePositionAndTheAmountAreChecked(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -10000, 'Corner Grocery', 'groceries', 'booked', "
                + "'csv', 'f7', 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (7, -10000, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (7, 1, -6000, 1)").update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id, note) values (7, 2, -4000, 2, 'bread')")
                .update();

        assertThatThrownBy(() -> jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) "
                + "values (7, 2, -1, 1)").update()).hasMessageContaining("UNIQUE");
        assertThatThrownBy(() -> jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) "
                + "values (7, 3, 0, 1)").update()).hasMessageContaining("CHECK");
        assertThatThrownBy(() -> jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) "
                + "values (99, 1, -1, 1)").update()).hasMessageContaining("FOREIGN KEY");
    }
}
