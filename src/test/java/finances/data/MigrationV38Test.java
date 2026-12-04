package finances.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

/** A database at version 37 migrates to 38: the business-fixed-costs tables are added empty and nothing that was there changes (issue #175). */
class MigrationV38Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void everyRowOfAVersion37DatabaseIsIntactAndTheNewTablesAreEmpty(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("37").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Everyday current account', 'private', 'current', 'manual', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into fixed_cost (name, scope, amount_cents, rhythm, first_due, created_at) values ('Own office rent', 'business', 90000, 'monthly', '2026-01-01', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("update notification_settings set include_amounts_and_names = 1, free_to_spend_below_cents = 2500 where id = 1").update();
        jdbc.sql("insert into private_expenses_state (id, applied_as_of) values (1, '2026-01-15T06:00:00Z')").update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select count(*) from account").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select amount_cents from fixed_cost where name = 'Own office rent'").query(Long.class).single()).isEqualTo(90000L);
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(2500L);
        assertThat(jdbc.sql("select applied_as_of from private_expenses_state where id = 1").query(String.class).single()).isEqualTo("2026-01-15T06:00:00Z");
        assertThat(jdbc.sql("select count(*) from business_fixed_cost").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from business_fixed_costs_fetch").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from business_fixed_costs_state").query(Integer.class).single()).isZero();
    }

    @Test
    void theTablesRefuseWhatTheContractRefuses(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);

        jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due) values ('a', 'Office rent', 0, 'EUR', 'monthly', '2026-02-01')").update();
        assertThatThrownBy(() -> jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due) values ('a', 'Again', 1, 'EUR', 'monthly', '2026-02-01')").update())
                .as("the id is the key").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due) values ('b', 'X', -1, 'EUR', 'monthly', '2026-02-01')").update())
                .as("no negative amount").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due) values ('c', 'X', 1, 'USD', 'monthly', '2026-02-01')").update())
                .as("euro only").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into business_fixed_cost (id, name, amount_cents, currency, rhythm, next_due) values ('d', 'X', 1, 'EUR', 'weekly', '2026-02-01')").update())
                .as("a known rhythm").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into business_fixed_costs_fetch (started_at, finished_at, trigger, outcome) values ('a', 'b', 'full', 'ok')").update())
                .as("a known trigger").isNotNull();
        assertThatThrownBy(() -> jdbc.sql("insert into business_fixed_costs_state (id, applied_as_of) values (2, 'x')").update()).as("one row").isNotNull();
    }
}
