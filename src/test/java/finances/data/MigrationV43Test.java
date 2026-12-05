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

/** A database at version 42 migrates to 43: the debt lender and link tables are added empty and nothing that was there changes (issue #287). */
class MigrationV43Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void everyRowOfAVersion42DatabaseIsIntactAndTheNewTablesAreEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("42").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Car loan', 'private', 'debt', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into debt (account_id, debt_kind, entered_at) values (1, 'general', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into debt_terms (account_id, applies_from, rate_thousandths, monthly_amount_cents, entered_at) values (1, '2026-01-01', 6000, 20000, '2026-01-01T00:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from account").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select monthly_amount_cents from debt_terms").query(Long.class).single()).isEqualTo(20000L);
        assertThat(jdbc.sql("select count(*) from debt_lender").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from debt_link").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from debt_link_rejection").query(Integer.class).single()).isZero();
    }

    @Test
    void theTablesRefuseWhatTheRulesRefuse(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Car loan', 'private', 'debt', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Everyday', 'private', 'current', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into debt (account_id, debt_kind, entered_at) values (1, 'general', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("""
                insert into transactions (account_id, booking_date, amount_cents, status, source, fingerprint, first_seen_at, last_seen_at)
                values (2, '2026-03-02', -20000, 'booked', 'csv', 'f1', '2026-03-02T00:00:00Z', '2026-03-02T00:00:00Z')""").update();

        assertThatThrownBy(() -> jdbc.sql("insert into debt_lender (account_id, changed_at) values (1, 'x')").update())
                .as("a lender has a name or an IBAN").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into debt_lender (account_id, counterparty_name, changed_at) values (2, 'Example Bank', 'x')").update())
                .as("a lender needs a debt").isNotNull();
        jdbc.sql("insert into debt_link (transaction_id, account_id, linked_at) values (1, 1, 'x')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into debt_link (transaction_id, account_id, linked_at) values (1, 1, 'y')").update())
                .as("one transaction, one link").isNotNull();
        jdbc.sql("insert into debt_link_rejection (account_id, transaction_id, rejected_at) values (1, 1, 'x')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into debt_link_rejection (account_id, transaction_id, rejected_at) values (1, 1, 'y')").update())
                .as("one dismissal per debt and transaction").isNotNull();
    }
}
