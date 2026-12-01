package finances.data;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.IncomeService;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** A database at version 29 migrates to 30: the built-in income source of the private expenses exists only where expenses are stored (issue #296). */
class MigrationV30Test {

    private static SQLiteDataSource source(Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        return dataSource;
    }

    private static JdbcClient at29(SQLiteDataSource dataSource) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("29").load().migrate();
        return JdbcClient.create(dataSource);
    }

    private static void migrate(SQLiteDataSource dataSource) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    }

    private static void bookkeepingAccount(JdbcClient jdbc) {
        jdbc.sql("insert into account (id, name, scope, kind, source, created_at) values (1, 'Private expenses (bookkeeping)', 'private', 'current', "
                + "'bookkeeping', '2026-03-01T10:00:00Z')").update();
    }

    @Test
    void aDatabaseWithExpensesGetsExactlyOneBuiltInSourceAndKeepsEverySourceItHad(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        JdbcClient jdbc = at29(dataSource);
        bookkeepingAccount(jdbc);
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, status, source, fingerprint, occurrence, raw, first_seen_at, "
                + "last_seen_at) values (1, 1, '2026-03-02', -1234, 'booked', 'bookkeeping', 'f1', 1, 'raw', '2026-03-02T10:00:00Z', "
                + "'2026-03-02T10:00:00Z')").update();
        jdbc.sql("insert into income_source (id, name, kind, created_at) values (7, 'Monthly allowance', 'irregular', '2026-03-01T10:00:00Z')").update();

        migrate(dataSource);

        assertThat(jdbc.sql("select name || ':' || kind || ':' || builtin from income_source where builtin is not null").query(String.class).list())
                .containsExactly(IncomeService.BUSINESS_PAID_NAME + ":irregular:business_paid");
        assertThat(jdbc.sql("select name || ':' || ifnull(builtin, '-') from income_source where id = 7").query(String.class).single())
                .isEqualTo("Monthly allowance:-");
        assertThat(jdbc.sql("select count(*) from income_source").query(Long.class).single()).isEqualTo(2L);
        assertThat(jdbc.sql("select created_at from income_source where builtin is not null").query(String.class).single()).endsWith("Z");
    }

    @Test
    void aDatabaseWithoutExpensesGetsNone(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        JdbcClient jdbc = at29(dataSource);
        bookkeepingAccount(jdbc);

        migrate(dataSource);

        assertThat(jdbc.sql("select count(*) from income_source").query(Long.class).single()).isZero();
    }

    @Test
    void aSecondBuiltInRowIsRefusedByTheDatabase(@TempDir Path folder) {
        SQLiteDataSource dataSource = source(folder);
        migrate(dataSource);
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into income_source (name, kind, builtin, created_at) values ('A', 'irregular', 'business_paid', '2026-03-01T10:00:00Z')").update();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("insert into income_source (name, kind, builtin, created_at) "
                + "values ('B', 'irregular', 'business_paid', '2026-03-01T10:00:00Z')").update()).isInstanceOf(RuntimeException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("insert into income_source (name, kind, builtin, created_at) "
                + "values ('C', 'irregular', 'other', '2026-03-01T10:00:00Z')").update()).isInstanceOf(RuntimeException.class);
    }

    @Test
    void theNameTheMigrationInsertsIsTheNameTheCodeUses() throws Exception {
        String sql = new String(getClass().getResourceAsStream("/db/migration/V30__business_paid_income.sql").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);

        assertThat(sql).contains("'" + IncomeService.BUSINESS_PAID_NAME + "'");
    }
}
