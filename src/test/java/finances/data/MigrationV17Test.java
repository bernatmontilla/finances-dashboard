package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 16 migrates to 17 with no transaction marked as a transfer and no choice of the owner (issue #96). Fictional data only. */
class MigrationV17Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void transactionsFromVersion16AreNoTransfersAndKeepEverythingElse(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("16").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (2, 'Savings', 'private', 'savings', "
                + "'manual', 'NL24XMPL0000000002', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, raw, "
                + "first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -10000, 'NL24XMPL0000000002', 'booked', 'csv', 'f', 'raw line', "
                + "'2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        jdbc.sql("insert into transaction_note (transaction_id, note, updated_at) values (7, 'my note', '2026-06-16T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        var row = jdbc.sql("select * from transactions where id = 7").query().singleRow();
        assertThat(row.get("is_transfer")).isEqualTo(0);
        assertThat(row.get("transfer_with")).isNull();
        assertThat(row.get("amount_cents")).isEqualTo(-10000);
        assertThat(jdbc.sql("select note from transaction_note where transaction_id = 7").query(String.class).single()).isEqualTo("my note");
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1").query(Long.class).single()).isZero();
    }
}
