package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Which transactions are transfers between the owner's own accounts (issue #96). Fictional data only. */
class TransferServiceTest {

    private static final String P = "NL51XMPL0000000001";
    private static final String S = "NL24XMPL0000000002";
    private static final String B = "NL94XMPL0000000003";
    private static final String L = "NL67XMPL0000000004";
    private static final String SHOP = "NL10SHOP0000000101";

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-20T10:00:00Z"), ZoneOffset.UTC);

    private JdbcClient jdbc;
    private TransferService transfers;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        transfers = new TransferService(jdbc, CLOCK, new DataSourceTransactionManager(dataSource));
        account(1, "Everyday", "private", "current", P);
        account(2, "Savings", "private", "savings", S);
        account(3, "Company", "business", "current", B);
        account(4, "Loan", "private", "debt", L);
    }

    private void account(int id, String name, String scope, String kind, String iban) {
        jdbc.sql("insert into account (id, name, scope, kind, source, iban, created_at) values (?, ?, ?, ?, 'manual', ?, '2026-06-01T10:00:00Z')")
                .params(id, name, scope, kind, iban).update();
    }

    private void tx(int id, int account, String day, long cents, String iban) {
        tx(id, account, day, cents, iban, "booked");
    }

    private void tx(int id, int account, String day, long cents, String iban, String status) {
        jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, occurrence, "
                        + "raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, ?, ?, 'csv', ?, 1, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z')")
                .params(id, account, day, cents, iban, status, "f" + id).update();
    }

    private boolean isTransfer(int id) {
        return jdbc.sql("select is_transfer from transactions where id = ?").param(id).query(Integer.class).single() == 1;
    }

    private Long with(int id) {
        return jdbc.sql("select transfer_with from transactions where id = ?").param(id).query((rs, n) -> {
            long value = rs.getLong(1);
            return rs.wasNull() ? null : value;
        }).list().getFirst();
    }

    // ----- pairing

    @Test
    void anOutgoingAndAnIncomingMoveWithTheIbanOfOneSideFormOnePair() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-03", 10000, null);

        assertThat(transfers.recognise()).isEqualTo(2);

        assertThat(isTransfer(1)).isTrue();
        assertThat(isTransfer(2)).isTrue();
        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
    }

    @Test
    void theEvidenceMayComeFromTheIncomingSideOnly() {
        tx(1, 1, "2026-03-02", -10000, null);
        tx(2, 2, "2026-03-02", 10000, P);

        transfers.recognise();

        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
    }

    @Test
    void aMoveFromPrivateToBusinessPairsAndSaysItCrossesScopes() {
        tx(1, 1, "2026-03-02", -25000, B);
        tx(2, 3, "2026-03-02", 25000, P);

        transfers.recognise();

        assertThat(with(1)).isEqualTo(2L);
        assertThat(transfers.transfer(1).crossesScope()).isTrue();
        assertThat(transfers.transfer(2).crossesScope()).isTrue();
        assertThat(transfers.transfer(1).otherAccountName()).isEqualTo("Company");
    }

    @Test
    void moneyTheBusinessPaysToThePrivateAccountIsNotATransferOnEitherSide() {
        tx(1, 3, "2026-03-02", -50000, P);
        tx(2, 1, "2026-03-02", 50000, B);

        transfers.recognise();

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
    }

    @Test
    void aPaymentToAnOwnAccountWithoutTransactionsIsATransferWithoutAPair() {
        tx(1, 1, "2026-03-02", -5000, L);

        transfers.recognise();

        assertThat(isTransfer(1)).isTrue();
        assertThat(with(1)).isNull();
        assertThat(transfers.transfer(1).kind()).isEqualTo(Transfer.Kind.OWN_ACCOUNT);
    }

    @Test
    void anEqualAmountWithoutTheIbanEvidenceIsNotPaired() {
        tx(1, 1, "2026-03-02", -10000, SHOP);
        tx(2, 2, "2026-03-02", 10000, null);

        assertThat(transfers.recognise()).isZero();

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
    }

    @Test
    void datesFourDaysApartPairAndFiveDaysApartDoNot() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-06", 10000, null);
        tx(3, 1, "2026-04-02", -20000, S);
        tx(4, 2, "2026-04-07", 20000, null);

        transfers.recognise();

        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(3)).as("five days apart: not paired").isNull();
        assertThat(isTransfer(3)).as("but its IBAN names an own account").isTrue();
        assertThat(isTransfer(4)).isFalse();
    }

    @Test
    void amountsThatDifferByOneCentDoNotPair() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-02", 10001, null);

        transfers.recognise();

        assertThat(with(1)).isNull();
        assertThat(isTransfer(1)).isTrue();
        assertThat(isTransfer(2)).isFalse();
    }

    @Test
    void weeklyEqualTransfersPairWithTheirOwnWeekNeverAcrossWeeks() {
        for (int week = 0; week < 4; week++) {
            String out = "2026-03-" + String.format("%02d", 2 + 7 * week);
            String in = "2026-03-" + String.format("%02d", 5 + 7 * week);
            tx(10 + week, 1, out, -2500, S);
            tx(20 + week, 2, in, 2500, null);
        }

        transfers.recognise();

        for (int week = 0; week < 4; week++) {
            assertThat(with(10 + week)).isEqualTo(20L + week);
            assertThat(with(20 + week)).isEqualTo(10L + week);
        }
    }

    @Test
    void ofTwoIncomingCandidatesTheCloserDateWinsAndAtTheSameDateTheLowerId() {
        tx(1, 1, "2026-03-10", -10000, S);
        tx(2, 2, "2026-03-12", 10000, null);
        tx(3, 2, "2026-03-11", 10000, null);
        tx(4, 1, "2026-04-10", -10000, S);
        tx(6, 2, "2026-04-11", 10000, null);
        tx(5, 2, "2026-04-11", 10000, null);

        transfers.recognise();

        assertThat(with(1)).isEqualTo(3L);
        assertThat(isTransfer(2)).as("the other candidate is left").isFalse();
        assertThat(with(4)).isEqualTo(5L);
        assertThat(isTransfer(6)).isFalse();
    }

    @Test
    void runningAgainChangesNothingAndNoRowIsInTwoPairs() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-03", 10000, null);
        transfers.recognise();

        assertThat(transfers.recognise()).isZero();

        tx(3, 1, "2026-03-02", -10000, S);
        assertThatThrownBy(() -> jdbc.sql("update transactions set transfer_with = 2 where id = 3").update())
                .hasMessageContaining("UNIQUE");
    }

    @Test
    void aDeliveryThatChangesAmountDropsThePairAtTheNextRun() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-03", 10000, null);
        transfers.recognise();

        jdbc.sql("update transactions set amount_cents = 10100 where id = 2").update();
        transfers.recognise();

        assertThat(with(1)).isNull();
        assertThat(with(2)).isNull();
        assertThat(isTransfer(1)).as("its IBAN still names an own account").isTrue();
        assertThat(isTransfer(2)).isFalse();
    }

    @Test
    void aRowWhoseIbanNamesAThirdOwnAccountIsNotPairedWithAnother() {
        tx(1, 1, "2026-03-02", -10000, L);
        tx(2, 2, "2026-03-02", 10000, P);

        transfers.recognise();

        assertThat(with(1)).isNull();
        assertThat(with(2)).isNull();
        assertThat(isTransfer(1)).isTrue();
        assertThat(isTransfer(2)).as("a move to the loan, and a payment from Everyday that has no other side here").isTrue();
    }

    @Test
    void aPaymentFromAStrangerIsNeverPairedWithAnOutgoingMoveOfTheSameAmount() {
        tx(1, 1, "2026-03-02", -123456, B);
        tx(10, 3, "2026-03-02", 123456, SHOP);
        tx(11, 3, "2026-03-02", 123456, P);
        tx(12, 3, "2026-03-03", 123456, SHOP);
        tx(2, 1, "2026-05-02", -5000, S);
        tx(20, 2, "2026-05-03", 5000, SHOP);

        transfers.recognise();

        assertThat(with(1)).as("the row that names the outgoing account wins, though its id is higher").isEqualTo(11L);
        assertThat(isTransfer(10)).as("the client's payment stays income").isFalse();
        assertThat(isTransfer(12)).isFalse();
        assertThat(isTransfer(20)).as("a lone credit from a stranger is not the other side").isFalse();
        assertThat(with(2)).isNull();
        assertThat(isTransfer(2)).as("its own IBAN still names an own account").isTrue();
    }

    @Test
    void aPendingRowIsNeverATransfer() {
        tx(1, 1, "2026-03-02", -10000, S, "pending");
        tx(2, 2, "2026-03-03", 10000, P, "pending");
        tx(3, 1, "2026-03-04", -500, L, "pending");

        assertThat(transfers.recognise()).isZero();

        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1").query(Integer.class).single()).isZero();
    }

    @Test
    void aPaymentToTheRowsOwnAccountIbanIsNotATransfer() {
        tx(1, 1, "2026-03-02", -10000, P);

        transfers.recognise();

        assertThat(isTransfer(1)).isFalse();
    }

    @Test
    void theIbanIsComparedWithoutSpacesAndInUpperCase() {
        tx(1, 1, "2026-03-02", -10000, "nl24 xmpl 0000 000002");
        tx(2, 2, "2026-03-02", 10000, null);

        transfers.recognise();

        assertThat(with(1)).isEqualTo(2L);
    }

    // ----- what the owner decides

    @Test
    void notATransferFreesBothSidesAndTheyArePairedNoMoreUntilTheDashboardDecidesAgain() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-03", 10000, null);
        transfers.recognise();

        transfers.markNotTransfer(1);
        transfers.recognise();

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
        assertThat(transfers.transfer(2).kind()).isEqualTo(Transfer.Kind.NOT_TRANSFER);

        transfers.undoChoice(2);

        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Integer.class).single()).isZero();
    }

    @Test
    void markedByHandARowSurvivesRecognitionAndCanBeHandedBack() {
        tx(1, 1, "2026-03-02", -4200, SHOP);

        transfers.markTransfer(1);
        transfers.recognise();

        assertThat(isTransfer(1)).isTrue();
        assertThat(with(1)).isNull();
        assertThat(transfers.transfer(1).kind()).isEqualTo(Transfer.Kind.HAND);

        transfers.undoChoice(1);

        assertThat(isTransfer(1)).isFalse();
    }

    @Test
    void theHandActionsRefuseWhatTheyCannotDo() {
        tx(1, 1, "2026-03-02", -4200, SHOP);
        tx(2, 1, "2026-03-02", -4200, SHOP, "pending");
        tx(3, 1, "2026-03-02", -100, L);
        transfers.recognise();

        assertThatThrownBy(() -> transfers.markTransfer(3)).isInstanceOf(TransferException.class)
                .extracting(e -> ((TransferException) e).reason()).isEqualTo(TransferException.Reason.ALREADY_TRANSFER);
        assertThatThrownBy(() -> transfers.markTransfer(2)).extracting(e -> ((TransferException) e).reason())
                .isEqualTo(TransferException.Reason.NOT_BOOKED);
        assertThatThrownBy(() -> transfers.markNotTransfer(2)).extracting(e -> ((TransferException) e).reason())
                .isEqualTo(TransferException.Reason.NOT_BOOKED);
        assertThatThrownBy(() -> transfers.undoChoice(2)).extracting(e -> ((TransferException) e).reason())
                .isEqualTo(TransferException.Reason.NOT_BOOKED);
        assertThatThrownBy(() -> transfers.markTransfer(99)).extracting(e -> ((TransferException) e).reason())
                .isEqualTo(TransferException.Reason.NOT_FOUND);
    }

    @Test
    void whatWasDecidedByHandIsKeptWhenRowsAreDeliveredAgain() {
        tx(1, 1, "2026-03-02", -4200, SHOP);
        transfers.markTransfer(1);
        // What a delivery does to a stored row: the fields the source owns are rewritten, the rest is left alone.
        jdbc.sql("update transactions set last_seen_at = '2026-06-18T10:00:00Z', description = 'again' where id = 1").update();

        transfers.recognise();

        assertThat(isTransfer(1)).isTrue();
        assertThat(jdbc.sql("select choice from transfer_choice where transaction_id = 1").query(String.class).single()).isEqualTo("transfer");
    }

    // ----- what a page shows

    @Test
    void theViewsSayWhatEachRowIsAndLeaveOutThePlainOnes() {
        tx(1, 1, "2026-03-02", -10000, S);
        tx(2, 2, "2026-03-03", 10000, null);
        tx(3, 1, "2026-03-04", -5000, L);
        tx(4, 1, "2026-03-05", -700, SHOP);
        transfers.recognise();

        var views = transfers.transfers(List.of(1L, 2L, 3L, 4L));

        assertThat(views).containsOnlyKeys(1L, 2L, 3L);
        assertThat(views.get(1L).kind()).isEqualTo(Transfer.Kind.PAIRED);
        assertThat(views.get(1L).otherId()).isEqualTo(2L);
        assertThat(views.get(1L).otherAccountName()).isEqualTo("Savings");
        assertThat(views.get(1L).crossesScope()).isFalse();
        assertThat(views.get(3L).ownAccountName()).isEqualTo("Loan");
        assertThat(transfers.transfers(List.of())).isEmpty();
    }

    // ----- hard rule 11

    @Test
    void noAmountIbanOrAccountNameIsWrittenToTheLog() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        root.addAppender(log);
        root.setLevel(Level.DEBUG);
        try {
            tx(1, 1, "2026-03-02", -123456, S);
            tx(2, 2, "2026-03-03", 123456, null);
            tx(3, 1, "2026-03-04", -777, SHOP);
            transfers.recognise();
            transfers.markNotTransfer(1);
            transfers.undoChoice(1);
            transfers.markTransfer(3);
            transfers.undoChoice(3);
            transfers.transfers(List.of(1L, 2L, 3L));
        } finally {
            root.detachAppender(log);
            root.setLevel(before);
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain(S, P, SHOP, "1234", "777", "Savings", "Everyday");
        assertThat(log.list).as("the log was captured").isNotEmpty();
    }

    @Test
    void aLargeRunWritesEveryPairWholeAndEveryPointerHasOnePointingBack() {
        for (int i = 0; i < 300; i++) {
            tx(1000 + i, 1, "2026-03-02", -(1000 + i), S);
            tx(5000 + i, 2, "2026-03-03", 1000 + i, null);
        }

        assertThat(transfers.recognise()).isEqualTo(600);

        assertThat(jdbc.sql("select count(*) from transactions a join transactions b on b.id = a.transfer_with where b.transfer_with = a.id")
                .query(Integer.class).single()).isEqualTo(600);
        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1").query(Integer.class).single()).isEqualTo(600);
    }
}
