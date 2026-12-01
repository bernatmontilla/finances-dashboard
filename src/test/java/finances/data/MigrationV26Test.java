package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 25 migrates to 26 keeping every balance, with the thinning floor at the highest balance id (issue #123). */
class MigrationV26Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    @Test
    void theFloorIsTheHighestBalanceIdAndNoBalanceChanges(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("25").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Everyday', 'private', 'current', 'manual', "
                + "'2026-03-01T10:00:00Z')").update();
        jdbc.sql("insert into balance (id, account_id, amount_cents, balance_date, entered_at, as_of_basis) values "
                + "(7, 1, 1000, '2026-03-02', '2026-03-02T10:00:00Z', 'fetched'), (9, 1, 2000, '2026-03-02', '2026-03-02T11:00:00Z', 'fetched')")
                .update();

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.sql("select balance_id from balance_thinning_floor").query(Long.class).single()).isEqualTo(9L);
        assertThat(jdbc.sql("select count(*) from balance where as_of_basis = 'fetched'").query(Long.class).single()).isEqualTo(2L);
    }

    @Test
    void anEmptyDatabaseGetsFloorZero(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(JdbcClient.create(dataSource).sql("select balance_id from balance_thinning_floor").query(Long.class).single()).isZero();
    }
}
