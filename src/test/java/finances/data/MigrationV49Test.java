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

/** A database at version 48 migrates to 49: the table of a debt's fixed cost is added empty and nothing that was there changes (issue #288). */
class MigrationV49Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void everyRowOfAVersion48DatabaseIsIntactAndTheNewTableIsEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("48").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Car loan', 'private', 'debt', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into debt (account_id, debt_kind, entered_at) values (1, 'general', '2026-01-01T00:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from account").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from debt").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from debt_fixed_cost").query(Integer.class).single()).isZero();
    }

    @Test
    void theTableRefusesWhatTheRulesRefuseAndTheLinkGoesWithTheFixedCost(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Car loan', 'private', 'debt', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Everyday', 'private', 'current', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into debt (account_id, debt_kind, entered_at) values (1, 'general', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into fixed_cost (name, scope, amount_cents, rhythm, first_due, created_at) values ('Car loan', 'private', 20000, 'monthly', '2026-06-01', 'x')").update();

        assertThatThrownBy(() -> jdbc.sql("insert into debt_fixed_cost (account_id, fixed_cost_id, linked_at) values (2, 1, 'x')").update())
                .as("only a debt").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into debt_fixed_cost (account_id, fixed_cost_id, linked_at) values (1, 99, 'x')").update())
                .as("only a fixed cost that exists").isNotNull();
        jdbc.sql("insert into debt_fixed_cost (account_id, fixed_cost_id, linked_at) values (1, 1, 'x')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into debt_fixed_cost (account_id, fixed_cost_id, linked_at) values (1, 1, 'y')").update())
                .as("one fixed cost per debt").isNotNull();

        jdbc.sql("delete from fixed_cost where id = 1").update();

        assertThat(jdbc.sql("select count(*) from debt_fixed_cost").query(Integer.class).single()).isZero();
    }
}
