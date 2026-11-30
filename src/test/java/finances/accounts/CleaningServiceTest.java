package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The background pass that derives the clean fields of rows that have none or an older version. Fictional data only. */
class CleaningServiceTest {

    private static final String CARD = "BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234";

    /** Counts the write transactions the pass opens, and the most rows any one of them wrote. */
    private static final class CountingManager extends DataSourceTransactionManager {
        int begun;
        int commits;
        /** Runs just before a batch's write transaction begins: what happens between the read of a batch and its write. */
        Runnable beforeBegin = () -> {
        };

        CountingManager(SQLiteDataSource dataSource) {
            super(dataSource);
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begun++;
            beforeBegin.run();
            super.doBegin(transaction, definition);
        }

        @Override
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
            commits++;
            super.doCommit(status);
        }
    }

    private JdbcClient jdbc;
    private CountingManager manager;
    private SQLiteDataSource dataSource;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new CountingManager(dataSource);
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (1, 'Everyday', 'private', 'current', "
                + "'manual', 'NL51XMPL0000000001', '2026-06-01T10:00:00Z')").update();
    }

    private void insert(int id, String counterparty, String description) {
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, description, status, source, "
                + "fingerprint, occurrence, raw, first_seen_at, last_seen_at) values (?, 1, '2026-06-15', -100, ?, ?, 'booked', 'csv', ?, 1, "
                + "'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                .params(id, counterparty, description, "f" + id).update();
    }

    private String clean(int id) {
        return jdbc.sql("select coalesce(clean_counterparty, '-') || '|' || coalesce(clean_description, '-') || '|' || coalesce(clean_version, '-')"
                + " from transactions where id = ?").param(id).query(String.class).single();
    }

    @Test
    void everyRowWithoutCleanFieldsGetsThemInBatchesAndASecondPassDoesNothing() {
        for (int i = 1; i <= 5; i++) {
            insert(i, null, CARD);
        }
        CleaningService cleaning = new CleaningService(jdbc, manager, 2);

        assertThat(cleaning.rederive()).isEqualTo(5);

        for (int i = 1; i <= 5; i++) {
            assertThat(clean(i)).isEqualTo("Corner Grocery||" + CleanText.VERSION);
        }
        assertThat(manager.commits).as("three batches of at most two rows").isEqualTo(3);
        assertThat(cleaning.rederive()).isZero();
        assertThat(manager.commits).as("nothing to write, no write transaction").isEqualTo(3);
    }

    @Test
    void rowsOfAnOlderVersionAreDoneAgainAndCurrentOnesAreNotRewritten() {
        insert(1, "Example Gym via Example Pay", "Membership");
        insert(2, "Example Landlord", "Rent");
        jdbc.sql("update transactions set clean_counterparty = 'old', clean_description = 'old', clean_pattern = 'none', clean_version = ? where id = 1")
                .param(CleanText.VERSION - 1).update();
        jdbc.sql("update transactions set clean_counterparty = 'kept', clean_description = 'kept', clean_pattern = 'none', clean_version = ? where id = 2")
                .param(CleanText.VERSION).update();

        assertThat(new CleaningService(jdbc, manager).rederive()).isEqualTo(1);

        assertThat(clean(1)).isEqualTo("Example Gym|Membership|" + CleanText.VERSION);
        assertThat(clean(2)).isEqualTo("kept|kept|" + CleanText.VERSION);
    }

    @Test
    void theDeliveredFieldsTheRawRecordAndTheNotesAreUntouched() {
        insert(1, "Example Gym via Example Pay", CARD);
        jdbc.sql("insert into transaction_note (transaction_id, note, updated_at) values (1, 'my note', '2026-06-16T10:00:00Z')").update();
        var before = jdbc.sql("select id, account_id, booking_date, value_date, amount_cents, counterparty_name, counterparty_iban, description, "
                + "status, source, reference, fingerprint, occurrence, raw, first_seen_at, last_seen_at from transactions").query().listOfRows();

        new CleaningService(jdbc, manager).rederive();

        var after = jdbc.sql("select id, account_id, booking_date, value_date, amount_cents, counterparty_name, counterparty_iban, description, "
                + "status, source, reference, fingerprint, occurrence, raw, first_seen_at, last_seen_at from transactions").query().listOfRows();
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.sql("select note from transaction_note where transaction_id = 1").query(String.class).single()).isEqualTo("my note");
    }

    @Test
    void sixteenHundredRowsAreDerivedAndNoWriteTransactionCoversMoreThanABatch() {
        for (int i = 1; i <= 1600; i++) {
            insert(i, i % 2 == 0 ? null : "Example Gym", i % 2 == 0 ? CARD : "Membership " + i);
        }
        CleaningService cleaning = new CleaningService(jdbc, manager);

        assertThat(cleaning.rederive()).isEqualTo(1600);

        assertThat(jdbc.sql("select count(*) from transactions where clean_version is null").query(Integer.class).single()).isZero();
        // 1,600 rows in batches of CleaningService.BATCH_SIZE: every transaction wrote at most that many.
        assertThat(manager.commits).isEqualTo((1600 + CleaningService.BATCH_SIZE - 1) / CleaningService.BATCH_SIZE);
    }

    @Test
    void theStartUpHookFillsInTheRowsOnAThreadOfItsOwn() throws Exception {
        insert(1, null, CARD);
        insert(2, "Example Gym via Example Pay", "Membership");

        new CleaningService(jdbc, manager).start();

        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline
                && jdbc.sql("select count(*) from transactions where clean_version is null").query(Integer.class).single() > 0) {
            Thread.sleep(50);
        }
        assertThat(clean(1)).isEqualTo("Corner Grocery||" + CleanText.VERSION);
        assertThat(clean(2)).isEqualTo("Example Gym|Membership|" + CleanText.VERSION);
    }

    @Test
    void aRowWhoseDeliveredTextChangedBetweenTheReadAndTheWriteIsLeftForTheNextPass() {
        insert(1, null, CARD);
        insert(2, "Example Landlord", "Rent January");
        // A restore swaps another database in after the batch was read: the row with the same id is a different transaction.
        manager.beforeBegin = () -> jdbc.sql("update transactions set counterparty_name = 'Example Gym', description = 'Membership' where id = 2")
                .update();

        assertThat(new CleaningService(jdbc, manager).rederive()).isEqualTo(1);

        assertThat(clean(1)).isEqualTo("Corner Grocery||" + CleanText.VERSION);
        assertThat(clean(2)).as("not derived from text it no longer has").isEqualTo("-|-|-");
    }
}
