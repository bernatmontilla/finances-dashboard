package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * Migrations 20 and 21 (issue #117): a database at version 19 (with the income tables of #179) holding the owner's data gets the new source without one row being
 * copied or changed, and the tables of the private-expenses source. Fictional data only.
 */
class BookkeepingSourceMigrationTest {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static Map<String, Long> rowCounts(JdbcClient jdbc) {
        Map<String, Long> counts = new LinkedHashMap<>();
        List<String> tables = jdbc.sql("select name from sqlite_schema where type = 'table' and name not like 'sqlite_%' "
                + "and name <> 'flyway_schema_history' order by name").query(String.class).list();
        for (String table : tables) {
            counts.put(table, jdbc.sql("select count(*) from \"" + table + "\"").query(Long.class).single());
        }
        return counts;
    }

    private static void fill(JdbcClient jdbc) {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'bank', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (2, 'Savings', 'private', 'savings', "
                + "'csv', 'NL24XMPL0000000002', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (3, 'Cash', 'private', 'current', "
                + "'manual', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into balance (account_id, amount_cents, balance_date, entered_at) values (3, 12345, '2026-06-10', "
                + "'2026-06-10T10:00:00Z')").update();
        for (int id = 1; id <= 3; id++) {
            jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                    + "reference, fingerprint, raw, first_seen_at, last_seen_at) values (?, ?, '2026-06-15', -1234, 'Corner Grocery', "
                    + "'groceries', 'booked', ?, ?, ?, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                    .params(id, id == 1 ? 1 : 2, id == 1 ? "bank" : "csv", "ref-" + id, "f" + id).update();
        }
        jdbc.sql("insert into transaction_note (transaction_id, note, updated_at) values (1, 'a note', '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into category (id, name, scope, created_at) values (900, 'Test category', 'private', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (1, 900, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (2, -1234, '2026-06-17T10:00:00Z')").update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (2, 1, -1234, 900)").update();
        jdbc.sql("insert into transfer_choice (transaction_id, choice, set_at) values (3, 'transfer', '2026-06-17T10:00:00Z')").update();
    }

    @Test
    void versionNineteenDataIsUnchangedAndTheDatabaseStaysSound(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("19").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        fill(jdbc);
        Map<String, Long> before = rowCounts(jdbc);
        String transactionsBefore = jdbc.sql("select group_concat(id || '|' || account_id || '|' || amount_cents || '|' || source || '|' || "
                + "reference || '|' || raw, ';') from (select * from transactions order by id)").query(String.class).single();
        assertThat(before.get("transactions")).isEqualTo(3);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        Map<String, Long> after = rowCounts(jdbc);
        before.forEach((table, count) -> assertThat(after.get(table)).as(table).isEqualTo(count));
        assertThat(jdbc.sql("select group_concat(id || '|' || account_id || '|' || amount_cents || '|' || source || '|' || reference || '|' || raw, ';') "
                + "from (select * from transactions order by id)").query(String.class).single()).isEqualTo(transactionsBefore);
        assertThat(jdbc.sql("pragma integrity_check").query(String.class).list()).containsExactly("ok");
        assertThat(jdbc.sql("pragma foreign_key_check").query(String.class).list()).isEmpty();
        assertThat(jdbc.sql("select max(version + 0) from flyway_schema_history where success = 1").query(Integer.class).single()).isEqualTo(NewestMigration.version());
    }

    @Test
    void theNewSourceIsAcceptedAndAnyOtherStillRefused(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("19").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        fill(jdbc);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (50, 'Private expenses (bookkeeping)', 'private', "
                + "'current', 'bookkeeping', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, status, source, reference, fingerprint, first_seen_at, "
                + "last_seen_at) values (50, '2026-06-15', -500, 'booked', 'bookkeeping', 'exp-1', 'f50', '2026-06-16T10:00:00Z', "
                + "'2026-06-16T10:00:00Z')").update();

        assertThat(jdbc.sql("select count(*) from transactions where source = 'bookkeeping'").query(Long.class).single()).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('X', 'private', 'current', "
                + "'other', '2026-06-01T10:00:00Z')").update()).hasMessageContaining("CHECK");
        assertThatThrownBy(() -> jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, status, source, fingerprint, "
                + "first_seen_at, last_seen_at) values (50, '2026-06-15', -1, 'booked', 'other', 'f51', 'x', 'x')").update())
                .hasMessageContaining("CHECK");
        // The old sources still work, and a second bookkeeping account is not possible.
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Y', 'private', 'current', 'bank', '2026-06-01T10:00:00Z')")
                .update();
        assertThatThrownBy(() -> jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Z', 'private', 'current', "
                + "'bookkeeping', '2026-06-01T10:00:00Z')").update()).hasMessageContaining("UNIQUE");
    }

    @Test
    void theFetchAndStateTablesExistAndCheckTheirCodes(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("insert into private_expenses_fetch (started_at, finished_at, trigger, outcome, requested_from) values "
                + "('2026-11-26T04:30:00Z', '2026-11-26T04:30:01Z', 'confirm', 'guarded', '2026-08-28')").update();
        jdbc.sql("insert into private_expenses_state (id, applied_as_of) values (1, '2026-11-26T04:00:00Z')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into private_expenses_fetch (started_at, finished_at, trigger, outcome, requested_from) "
                + "values ('a', 'b', 'other', 'ok', 'c')").update()).hasMessageContaining("CHECK");
        assertThatThrownBy(() -> jdbc.sql("insert into private_expenses_fetch (started_at, finished_at, trigger, outcome, requested_from) "
                + "values ('a', 'b', 'user', 'other', 'c')").update()).hasMessageContaining("CHECK");
        assertThatThrownBy(() -> jdbc.sql("insert into private_expenses_state (id, applied_as_of) values (2, 'x')").update())
                .hasMessageContaining("CHECK");
    }
}
