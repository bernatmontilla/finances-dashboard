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

/** A database at version 60 migrates to 61: the proposal tables get a kind, the owner's rejections stay (issue #530). Fictional data only. */
class MigrationV61Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void aVersion60DatabaseKeepsItsRejectionAndItsIncomeSourcesAndRefillsTheProposalTablesLater(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("60").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into income_proposal (group_key, name, name_key, amount_cents, rhythm, first_due, latest_booked, detected_at) values "
                + "('i|NL53SHOP0000000103', 'Example Client BV', 'example client bv', 10000, 'monthly', '2026-12-02', '2026-12-02', "
                + "'2026-12-03T10:00:00Z')").update();
        jdbc.sql("insert into income_rejection (counterparty_iban, name_key, name, amount_cents, rejected_at) values "
                + "('NL53SHOP0000000103', 'example client bv', 'Example Client BV', 12345, '2026-11-01T10:00:00Z')").update();
        jdbc.sql("insert into income_source (name, kind, created_at) values ('Extras', 'irregular', '2026-06-01T10:00:00Z')").update();
        String rejection = jdbc.sql("select id || '|' || ifnull(counterparty_iban, '') || '|' || name_key || '|' || name || '|' || amount_cents "
                + "|| '|' || rejected_at from income_rejection").query(String.class).single();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select id || '|' || ifnull(counterparty_iban, '') || '|' || name_key || '|' || name || '|' || amount_cents "
                + "|| '|' || rejected_at from income_rejection").query(String.class).single()).isEqualTo(rejection);
        assertThat(jdbc.sql("select count(*) from income_source").query(Integer.class).single()).isEqualTo(1);
        // Derived data: dropped and made again, filled by the next detection.
        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from income_proposal_charge").query(Integer.class).single()).isZero();
    }

    @Test
    void anIrregularProposalHasNoRhythmAndNoFirstDateAndARepeatingOneHasBoth(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        String insert = "insert into income_proposal (group_key, name, name_key, amount_cents, kind, rhythm, first_due, latest_booked, detected_at) "
                + "values ('%s', 'Example Client BV', 'example client bv', 10000, '%s', %s, %s, '2026-12-02', '2026-12-03T10:00:00Z')";

        assertThatThrownBy(() -> jdbc.sql(insert.formatted("a", "irregular", "'monthly'", "null")).update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert.formatted("b", "irregular", "null", "'2026-12-02'")).update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert.formatted("c", "repeating", "'monthly'", "null")).update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert.formatted("d", "repeating", "null", "'2026-12-02'")).update()).isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert.formatted("e", "weekly", "null", "null")).update()).isNotNull();
        assertThat(jdbc.sql(insert.formatted("f", "irregular", "null", "null")).update()).isEqualTo(1);
        assertThat(jdbc.sql(insert.formatted("g", "repeating", "'monthly'", "'2026-12-02'")).update()).isEqualTo(1);
    }
}
