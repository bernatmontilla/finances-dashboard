package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 13 migrates to 14 with the clean columns empty and nothing else changed. Fictional data only. */
class MigrationV14Test {

    @Test
    void transactionsFromVersion13KeepEverythingAndHaveNoCleanFieldsYet(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("13").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, raw, first_seen_at, last_seen_at) values (7, 1, '2026-06-15', -1101, null, 'BEA, Example Pay*Corner Grocery "
                + "NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234', 'booked', 'csv', 'f', 'raw line', "
                + "'2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')").update();
        jdbc.sql("insert into transaction_note (transaction_id, note, updated_at) values (7, 'my note', '2026-06-16T10:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        var row = jdbc.sql("select * from transactions where id = 7").query().singleRow();
        assertThat(row.get("clean_counterparty")).isNull();
        assertThat(row.get("clean_counterparty_iban")).isNull();
        assertThat(row.get("clean_description")).isNull();
        assertThat(row.get("clean_pattern")).isNull();
        assertThat(row.get("clean_version")).isNull();
        assertThat(row.get("description")).isEqualTo("BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234");
        assertThat(row.get("raw")).isEqualTo("raw line");
        assertThat(row.get("amount_cents")).isEqualTo(-1101);
        assertThat(jdbc.sql("select note from transaction_note where transaction_id = 7").query(String.class).single()).isEqualTo("my note");
    }
}
