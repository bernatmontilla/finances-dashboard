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

/** A database at version 23 migrates to 24 with an empty list of own IBANs and no changed row; the table keeps its rules (issue #149). */
class MigrationV24Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void versionTwentyThreeKeepsEveryRowAndGetsAnEmptyList(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("23").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', "
                + "'2026-03-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, status, source, fingerprint, occurrence, raw, first_seen_at, "
                + "last_seen_at) values (1, 1, '2026-03-10', -10000, 'booked', 'csv', 'f1', 1, 'raw', '2026-03-11T10:00:00Z', '2026-03-11T10:00:00Z')")
                .update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from own_iban").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 0").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from account").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anEntryHasOneRowPerIbanAndAValidScopeAndName(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        String insert = "insert into own_iban (iban, name, scope, created_at) values (?, ?, ?, '2026-03-12T10:00:00Z')";

        jdbc.sql(insert).params("NL67XMPL0000000004", "Old savings", "private").update();

        assertThatThrownBy(() -> jdbc.sql(insert).params("NL67XMPL0000000004", "Again", "private").update()).as("one row per IBAN").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params("NL24XMPL0000000002", "  ", "private").update()).as("a name").isNotNull();
        assertThatThrownBy(() -> jdbc.sql(insert).params("NL24XMPL0000000002", "Old", "company").update()).as("a scope").isNotNull();
        assertThat(jdbc.sql("select count(*) from own_iban").query(Long.class).single()).isEqualTo(1);
    }
}
