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

/**
 * A database at version 40 migrates to 41 and 42: every stored fixed cost link stays and is not chosen by hand (issue #68), and the table of
 * excluded proposal charges is there and empty (issue #133).
 */
class MigrationV41Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void anExistingLinkStaysAndIsNotChosenByHand(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("40").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', '2026-01-01T00:00:00Z')")
                .update();
        jdbc.sql("insert into fixed_cost (id, name, scope, amount_cents, rhythm, first_due, created_at) values (1, 'Example Gym', 'private', 2500, 'monthly', '2026-01-15', '2026-01-01T00:00:00Z')")
                .update();
        jdbc.sql("""
                insert into transactions (id, account_id, booking_date, amount_cents, currency, status, source, reference, first_seen_at, last_seen_at, raw, fingerprint)
                values (1, 1, '2026-02-15', -2500, 'EUR', 'booked', 'csv', 'R1', '2026-02-16T00:00:00Z', '2026-02-16T00:00:00Z', 'raw', 'fp1')""").update();
        jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at) values (1, '2026-02', 1, '2026-02-16T08:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select transaction_id from fixed_cost_match where fixed_cost_id = 1 and month = '2026-02'").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select matched_at from fixed_cost_match").query(String.class).single()).isEqualTo("2026-02-16T08:00:00Z");
        assertThat(jdbc.sql("select chosen_by_hand from fixed_cost_match").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal_exclusion").query(Integer.class).single()).isZero();
    }

    @Test
    void chosenByHandIsZeroOrOneAndAnExclusionGoesWithItsTransaction(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', '2026-01-01T00:00:00Z')")
                .update();
        jdbc.sql("insert into fixed_cost (id, name, scope, amount_cents, rhythm, first_due, created_at) values (1, 'Example Gym', 'private', 2500, 'monthly', '2026-01-15', '2026-01-01T00:00:00Z')")
                .update();
        jdbc.sql("""
                insert into transactions (id, account_id, booking_date, amount_cents, currency, status, source, reference, first_seen_at, last_seen_at, raw, fingerprint)
                values (1, 1, '2026-02-15', -2500, 'EUR', 'booked', 'csv', 'R1', '2026-02-16T00:00:00Z', '2026-02-16T00:00:00Z', 'raw', 'fp1')""").update();

        assertThatThrownBy(() -> jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at, chosen_by_hand) values (1, '2026-02', 1, 'x', 2)")
                .update()).isNotNull();
        jdbc.sql("insert into fixed_cost_proposal_exclusion (transaction_id, excluded_at) values (1, '2026-03-01T00:00:00Z')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into fixed_cost_proposal_exclusion (transaction_id, excluded_at) values (99, 'x')").update()).isNotNull();
        jdbc.sql("delete from transactions where id = 1").update();
        assertThat(jdbc.sql("select count(*) from fixed_cost_proposal_exclusion").query(Integer.class).single()).isZero();
    }
}
