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

/** A database at version 22 migrates to 23 with an empty rejection table and no changed row; the table keeps one row per pair (issue #148). */
class MigrationV23Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static void transaction(JdbcClient jdbc, int id, long cents) {
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, status, source, fingerprint, occurrence, raw, first_seen_at, "
                + "last_seen_at) values (?, 1, '2026-03-10', ?, 'booked', 'csv', ?, 1, 'raw', '2026-03-11T10:00:00Z', '2026-03-11T10:00:00Z')")
                .params(id, cents, "f" + id).update();
    }

    @Test
    void versionTwentyTwoKeepsEveryRowAndGetsAnEmptyRejectionTable(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("22").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', "
                + "'2026-03-01T10:00:00Z')").update();
        transaction(jdbc, 1, -10000);
        jdbc.sql("insert into transfer_choice (transaction_id, choice, set_at) values (1, 'transfer', '2026-03-12T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from transfer_rejection").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select choice from transfer_choice where transaction_id = 1").query(String.class).single()).isEqualTo("transfer");
    }

    @Test
    void aRejectionIsOnePairOfExistingTransactions(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', "
                + "'2026-03-01T10:00:00Z')").update();
        transaction(jdbc, 1, -10000);
        transaction(jdbc, 2, 10000);
        String insert = "insert into transfer_rejection (out_transaction_id, in_transaction_id, set_at) values (?, ?, '2026-03-12T10:00:00Z')";

        jdbc.sql(insert).params(1, 2).update();

        assertThatThrownBy(() -> jdbc.sql(insert).params(1, 2).update()).as("one row per pair").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params(1, 99).update()).as("a transaction that is not there").isNotNull();
        assertThat(jdbc.sql("select count(*) from transfer_rejection").query(Long.class).single()).isEqualTo(1);
    }
}
