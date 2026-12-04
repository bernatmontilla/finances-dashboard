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

    @Test
    void aRowWhoseDeliveredTextChangedBetweenTheReadAndTheWriteIsNeitherWrittenNorSetBackForTheRules() {
        insert(1, "Example Landlord", "Rent January");
        jdbc.sql("update transactions set clean_counterparty = 'old', clean_description = 'old', clean_pattern = 'none', clean_version = ?, "
                + "rules_checked = 1 where id = 1").param(CleanText.VERSION - 1).update();
        manager.beforeBegin = () -> jdbc.sql("update transactions set counterparty_name = 'Example Gym', description = 'Membership' where id = 1")
                .update();

        assertThat(new CleaningService(jdbc, manager).rederive()).isZero();

        assertThat(jdbc.sql("select rules_checked from transactions where id = 1").query(Integer.class).single()).isEqualTo(1);
        assertThat(clean(1)).isEqualTo("old|old|" + (CleanText.VERSION - 1));
    }

    // ----- a cut-off counterparty name is completed from the same IBAN (#113)

    private static final String GYM_IBAN = "NL10SHOP0000000101";

    private void insertOn(int id, String counterparty, String iban, String description, String date) {
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, counterparty_iban, description, status, "
                + "source, fingerprint, occurrence, raw, first_seen_at, last_seen_at) values (?, 1, ?, -100, ?, ?, ?, 'booked', 'csv', ?, 1, "
                + "'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                .params(id, date, counterparty, iban, description, "f" + id).update();
    }

    private String shownName(int id) {
        return jdbc.sql("select coalesce(clean_counterparty, '-') from transactions where id = ?").param(id).query(String.class).single();
    }

    private void businessAccount() {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (2, 'Company', 'business', 'current', "
                + "'manual', 'NL94XMPL0000000003', '2026-06-01T10:00:00Z')").update();
    }

    private String owned() {
        return jdbc.sql("select (select count(*) from transaction_note) || '/' || (select count(*) from transaction_category) || '/' "
                + "|| (select count(*) from category_rule) || '/' || (select count(*) from fixed_cost) || '/' "
                + "|| (select count(*) from fixed_cost_rejection)").query(String.class).single();
    }

    @Test
    void aCutOffNameBecomesTheLongerNameOfTheSameIbanOnAnyOwnAccountAndNoDeliveredFieldChanges() {
        businessAccount();
        insertOn(1, "Example Gy", GYM_IBAN, "Membership", "2026-06-01");
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, counterparty_iban, description, status, "
                + "source, fingerprint, occurrence, raw, first_seen_at, last_seen_at) values (2, 2, '2026-06-02', -100, 'Example Gym', "
                + "'NL10 SHOP 0000 0001 01', 'Membership', 'booked', 'csv', 'f2', 1, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                .update();
        var before = jdbc.sql("select counterparty_name, counterparty_iban, description from transactions where id = 1")
                .query().singleRow();
        String owners = owned();

        int n = new CleaningService(jdbc, manager).rederive();
        assertThat(shownName(1)).isEqualTo("Example Gym");
        assertThat(n).isEqualTo(3);
        assertThat(jdbc.sql("select clean_pattern || '/' || clean_version from transactions where id = 1").query(String.class).single())
                .isEqualTo("none/" + CleanText.VERSION);

        assertThat(shownName(1)).isEqualTo("Example Gym");
        assertThat(shownName(2)).isEqualTo("Example Gym");
        assertThat(jdbc.sql("select counterparty_name, counterparty_iban, description from transactions where id = 1")
                .query().singleRow()).isEqualTo(before);
        assertThat(owned()).isEqualTo(owners);
        assertThat(new CleaningService(jdbc, manager).rederive()).as("a second pass writes nothing").isZero();
    }

    @Test
    void nothingIsRepairedWithoutAnIbanOrOnDifferentIbans() {
        insertOn(1, "Example Gy", null, "Membership", "2026-06-01");
        insertOn(2, "Example Gym", null, "Membership", "2026-06-02");
        insertOn(3, "Example Gy", GYM_IBAN, "Membership", "2026-06-01");
        insertOn(4, "Example Gym", "NL80SHOP0000000102", "Membership", "2026-06-02");

        new CleaningService(jdbc, manager).rederive();

        assertThat(shownName(1)).isEqualTo("Example Gy");
        assertThat(shownName(3)).isEqualTo("Example Gy");
    }

    @Test
    void theKeyComesFromTheCleanIbanWhenTheIbanIsOnlyInTheDescription() {
        String sepa = "SEPA Overboeking IBAN: " + GYM_IBAN + " BIC: XMPLNL2A Naam: Example Gym Omschrijving: Membership";
        insertOn(1, "Example Gy", null, sepa, "2026-06-01");
        insertOn(2, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");

        new CleaningService(jdbc, manager).rederive();

        assertThat(shownName(1)).isEqualTo("Example Gym");
    }

    @Test
    void aProcessorSuffixIsNotBroughtBackFromAnotherRowsDeliveredName() {
        insertOn(1, "Example Gym", GYM_IBAN, "Membership", "2026-06-01");
        insertOn(2, "Example Gym via Example Pay", GYM_IBAN, "Membership", "2026-06-02");

        new CleaningService(jdbc, manager).rederive();

        assertThat(shownName(1)).isEqualTo("Example Gym");
        assertThat(shownName(2)).isEqualTo("Example Gym");
    }

    @Test
    void aRepairIsUndoneWhenItsEvidenceGoesOrASecondLongerNameArrives() {
        insertOn(1, "Example Gy", GYM_IBAN, "Membership", "2026-06-01");
        insertOn(2, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");
        CleaningService cleaning = new CleaningService(jdbc, manager);
        cleaning.rederive();
        assertThat(shownName(1)).isEqualTo("Example Gym");

        insertOn(3, "Example Gyro", GYM_IBAN, "Lunch", "2026-06-03");
        assertThat(cleaning.rederive()).as("derives the new row and puts the name back").isEqualTo(2);
        assertThat(shownName(1)).isEqualTo("Example Gy");

        jdbc.sql("delete from transactions where id in (2, 3)").update();
        cleaning.rederive();
        assertThat(shownName(1)).isEqualTo("Example Gy");
    }

    @Test
    void aRowThatIsDerivedAgainIsRepairedAgain() {
        insertOn(1, "Example Gy", GYM_IBAN, "Membership", "2026-06-01");
        insertOn(2, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");
        CleaningService cleaning = new CleaningService(jdbc, manager);
        cleaning.rederive();

        jdbc.sql("update transactions set clean_version = null, clean_counterparty = null where id = 1").update();
        cleaning.rederive();

        assertThat(shownName(1)).isEqualTo("Example Gym");
    }

    // ----- a missing name is filled from the same IBAN (issue #201), a mark says so (issue #202)

    @Test
    void aRowWithoutANameTakesTheOnlyNameOfItsIbanAndNoDeliveredFieldChanges() {
        businessAccount();
        insertOn(1, null, GYM_IBAN, "Membership", "2026-06-01");
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, counterparty_iban, description, status, "
                + "source, fingerprint, occurrence, raw, first_seen_at, last_seen_at) values (2, 2, '2026-06-02', -100, 'Example Gym', "
                + "'NL10 SHOP 0000 0001 01', 'Membership', 'booked', 'csv', 'f2', 1, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                .update();
        var before = jdbc.sql("select counterparty_name, counterparty_iban, description from transactions where id = 1").query().singleRow();
        String owners = owned();

        new CleaningService(jdbc, manager).rederive();

        assertThat(shownName(1)).isEqualTo("Example Gym");
        assertThat(jdbc.sql("select counterparty_name, counterparty_iban, description from transactions where id = 1").query().singleRow())
                .isEqualTo(before);
        assertThat(owned()).isEqualTo(owners);
        assertThat(new CleaningService(jdbc, manager).rederive()).as("a second pass writes nothing").isZero();
    }

    @Test
    void aRowWithoutANameStaysWithoutOneForTwoNamesNoNameOrNoIbanAndTheFillIsTakenBackWhenItsEvidenceGoes() {
        insertOn(1, null, GYM_IBAN, "Membership", "2026-06-01");
        insertOn(2, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");
        insertOn(3, null, null, "Membership", "2026-06-03");
        insertOn(4, null, "NL80SHOP0000000102", "Membership", "2026-06-04");
        CleaningService cleaning = new CleaningService(jdbc, manager);
        cleaning.rederive();
        assertThat(shownName(1)).isEqualTo("Example Gym");
        assertThat(shownName(3)).isEqualTo("-");
        assertThat(shownName(4)).isEqualTo("-");

        insertOn(5, "Example Energy", GYM_IBAN, "Bill", "2026-06-05");
        cleaning.rederive();
        assertThat(shownName(1)).as("two different names: the IBAN does not say who it is").isEqualTo("-");

        jdbc.sql("delete from transactions where id = 5").update();
        cleaning.rederive();
        assertThat(shownName(1)).isEqualTo("Example Gym");
        jdbc.sql("delete from transactions where id = 2").update();
        cleaning.rederive();
        assertThat(shownName(1)).as("the evidence is gone").isEqualTo("-");
    }

    @Test
    void aCompletedNameIsMarkedAndACleanedOrPlainNameIsNot() {
        insertOn(1, "Example Gy", GYM_IBAN, "Membership", "2026-06-01");
        insertOn(2, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");
        insertOn(3, null, GYM_IBAN, "Membership", "2026-06-03");
        insertOn(4, null, null, CARD, "2026-06-04");
        insertOn(5, "Example Telecom", "NL80SHOP0000000102", "Invoice", "2026-06-05");
        TransactionService transactions = new TransactionService(jdbc, java.time.Clock.systemUTC(), manager);
        assertThat(transactions.get(1).nameCompleted()).as("not derived yet").isFalse();

        new CleaningService(jdbc, manager).rederive();

        assertThat(transactions.get(1).nameCompleted()).as("cut off, made whole").isTrue();
        assertThat(transactions.get(3).nameCompleted()).as("missing, filled in").isTrue();
        assertThat(transactions.get(2).nameCompleted()).isFalse();
        assertThat(transactions.get(4).nameCompleted()).as("a name read from the text is a cleaning, not a completion").isFalse();
        assertThat(transactions.get(5).nameCompleted()).isFalse();
    }

    // ----- the private-expenses path (issue #203)

    @Test
    void anExpenseOfTheBookkeepingToolIsRepairedAtTheNextPassLikeAnyRowSoItNeedsNoCallOfItsOwn() {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (3, 'Private expenses', 'private', 'current', "
                + "'bookkeeping', null, '2026-06-01T10:00:00Z')").update();
        insertOn(1, "Example Gym", GYM_IBAN, "Membership", "2026-06-01");
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_name, counterparty_iban, description, status, "
                + "source, reference, fingerprint, occurrence, raw, first_seen_at, last_seen_at) values (2, 3, '2026-06-02', 500, 'Example Gy', "
                + "?, 'Day pass', 'booked', 'bookkeeping', 'exp-1', 'f2', 1, '{}', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                .param(GYM_IBAN).update();

        new CleaningService(jdbc, manager).rederive();

        assertThat(shownName(2)).isEqualTo("Example Gym");
    }

    @Test
    void aRowThatChangedBetweenTheReadAndTheWriteIsLeftAlone() {
        insertOn(1, "Example Gy", GYM_IBAN, "Membership", "2026-06-01");
        insertOn(2, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");
        CleaningService first = new CleaningService(jdbc, manager);
        first.rederive();
        jdbc.sql("update transactions set clean_counterparty = 'Example Gy' where id = 1").update();
        manager.beforeBegin = () -> jdbc.sql("update transactions set clean_counterparty = 'Hand edited by a restore' where id = 1").update();

        first.rederive();

        assertThat(shownName(1)).isEqualTo("Hand edited by a restore");
    }

    @Test
    void everyRepairIsWrittenInBatches() {
        for (int i = 0; i < 5; i++) {
            insertOn(10 + i, "Example Gy", GYM_IBAN, "Membership " + i, "2026-06-01");
        }
        insertOn(1, "Example Gym", GYM_IBAN, "Membership", "2026-06-02");
        CleaningService cleaning = new CleaningService(jdbc, manager, 2);
        cleaning.rederive();
        int commits = manager.commits;
        assertThat(commits).as("six rows derived in three batches, five repairs in three").isEqualTo(3 + 3);

        for (int i = 0; i < 5; i++) {
            assertThat(shownName(10 + i)).isEqualTo("Example Gym");
        }
    }

    @Test
    void theLogHoldsNoCounterpartyIbanOrAmount() {
        var log = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(CleaningService.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        log.addAppender(appender);
        try {
            insertOn(1, "SecretGymName", "NL10SHOP0000000101", "Membership", "2026-06-01");
            insertOn(2, "SecretGymNameLong", "NL10SHOP0000000101", "Membership", "2026-06-02");
            new CleaningService(jdbc, manager).start();
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (System.nanoTime() < deadline && !shownName(1).equals("SecretGymNameLong")) {
                Thread.sleep(50);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            log.detachAppender(appender);
        }
        assertThat(shownName(1)).isEqualTo("SecretGymNameLong");
        String everything = String.join("\n", appender.list.stream().map(e -> e.getFormattedMessage()).toList());
        assertThat(everything).doesNotContain("SecretGym", "NL10SHOP", "1.00", "100");
    }
}
