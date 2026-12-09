package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
    private SQLiteDataSource dataSource;
    private TransferService transfers;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        dataSource = new SQLiteDataSource(config);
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
        LogCapture log = LogCapture.open();
        try (log) {
            tx(1, 1, "2026-03-02", -123456, S);
            tx(2, 2, "2026-03-03", 123456, null);
            tx(3, 1, "2026-03-04", -777, SHOP);
            transfers.recognise();
            transfers.markNotTransfer(1);
            transfers.undoChoice(1);
            transfers.markTransfer(3);
            transfers.undoChoice(3);
            transfers.transfers(List.of(1L, 2L, 3L));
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

    // ----- pairing by hand and proposals (issue #148)

    private String choice(int id) {
        return jdbc.sql("select choice from transfer_choice where transaction_id = ?").param(id).query(String.class).optional().orElse(null);
    }

    private Long choiceWith(int id) {
        return jdbc.sql("select with_transaction_id from transfer_choice where transaction_id = ?").param(id).query((rs, n) -> {
            long value = rs.getLong(1);
            return rs.wasNull() ? null : value;
        }).optional().orElse(null);
    }

    private int rows(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }

    private void assertNothingStoredBy(Runnable action, TransferException.Reason reason) {
        int choices = rows("transfer_choice");
        int pairs = rows("transactions where is_transfer = 1");
        assertThatThrownBy(action::run).isInstanceOfSatisfying(TransferException.class, e -> assertThat(e.reason()).isEqualTo(reason));
        assertThat(rows("transfer_choice")).isEqualTo(choices);
        assertThat(rows("transactions where is_transfer = 1")).isEqualTo(pairs);
    }

    @Test
    void candidatesAreTheOppositeAmountOnAnotherOwnAccountWithinTheDaysAndNotInAPair() {
        account(5, "Cash book", "private", "current", "NL00XMPL0000000005");
        jdbc.sql("update account set source = 'bookkeeping' where id = 5").update();
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-14", 10000, null);      // 4 days apart: a candidate
        tx(3, 2, "2026-03-15", 10000, null);      // 5 days apart
        tx(4, 2, "2026-03-10", 10001, null);      // one cent off
        tx(5, 1, "2026-03-10", 10000, null);      // same account
        tx(6, 2, "2026-03-10", 10000, null, "pending");
        tx(7, 5, "2026-03-10", 10000, null);      // bookkeeping account
        tx(8, 3, "2026-03-09", 10000, null);      // 1 day apart, on the business account: a candidate, closer
        tx(9, 4, "2026-03-10", 10000, null);
        tx(10, 2, "2026-03-10", -10000, null);
        tx(11, 3, "2026-03-10", 10000, null);
        jdbc.sql("update transactions set is_transfer = 1, transfer_with = 11 where id = 9").update();
        jdbc.sql("update transactions set is_transfer = 1, transfer_with = 9 where id = 11").update();

        assertThat(transfers.candidates(1).stream().map(TransferCandidate::id).toList()).containsExactly(8L, 2L);
        assertThat(transfers.candidates(1).get(1).amount().cents()).isEqualTo(10000);
        assertThat(transfers.candidates(6)).as("a pending row has none").isEmpty();
        assertThat(transfers.candidates(7)).as("the bookkeeping account has none").isEmpty();
        assertThat(transfers.candidates(9).stream().map(TransferCandidate::id).toList()).as("a row in a recognised pair has candidates (#227), not its partner")
                .contains(1L).doesNotContain(11L);
        assertThat(transfers.candidates(99)).isEmpty();
    }

    @Test
    void pairingByHandMakesBothSidesATransferThatRecognitionAndAReimportLeaveAlone() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);

        transfers.pairByHand(1, 2);

        assertThat(isTransfer(1)).isTrue();
        assertThat(isTransfer(2)).isTrue();
        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
        assertThat(choice(1)).isEqualTo("transfer");
        assertThat(choice(2)).isEqualTo("transfer");
        assertThat(choiceWith(1)).isEqualTo(2L);
        assertThat(choiceWith(2)).isEqualTo(1L);
        assertThat(transfers.recognise()).isZero();
        assertThat(isTransfer(1)).isTrue();
        assertThat(with(1)).isEqualTo(2L);
        Transfer view = transfers.transfer(1);
        assertThat(view.kind()).isEqualTo(Transfer.Kind.HAND_PAIRED);
        assertThat(view.otherId()).isEqualTo(2L);
        assertThat(view.otherAccountName()).isEqualTo("Savings");
        assertThat(view.isTransferKind()).isTrue();
        assertThat(view.isByHand()).isTrue();
        assertThat(transfers.transfer(2).otherAccountName()).isEqualTo("Everyday");
        assertThat(transfers.candidates(1)).isEmpty();
    }

    @Test
    void pairingByHandRefusesWhatIsNoPairAndStoresNothing() {
        account(5, "Cash book", "private", "current", "NL00XMPL0000000005");
        jdbc.sql("update account set source = 'bookkeeping' where id = 5").update();
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        tx(3, 2, "2026-03-12", 10000, null, "pending");
        tx(4, 1, "2026-03-12", 10000, null);
        tx(5, 2, "2026-03-15", 10000, null);
        tx(6, 2, "2026-03-12", 9999, null);
        tx(7, 5, "2026-03-12", 10000, null);
        tx(8, 1, "2026-03-20", -5000, S);
        tx(9, 2, "2026-03-21", 5000, null);
        transfers.recognise();

        assertNothingStoredBy(() -> transfers.pairByHand(1, 3), TransferException.Reason.NOT_BOOKED);
        assertNothingStoredBy(() -> transfers.pairByHand(3, 1), TransferException.Reason.NOT_BOOKED);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 7), TransferException.Reason.BOOKKEEPING);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 4), TransferException.Reason.SAME_ACCOUNT);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 5), TransferException.Reason.NOT_A_CANDIDATE);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 6), TransferException.Reason.NOT_A_CANDIDATE);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 1), TransferException.Reason.NOT_A_CANDIDATE);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 99), TransferException.Reason.NOT_FOUND);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 9), TransferException.Reason.IN_PAIR);
        assertNothingStoredBy(() -> transfers.pairByHand(8, 2), TransferException.Reason.NOT_A_CANDIDATE);
        assertThat(isTransfer(1)).isFalse();
    }

    // ----- a row in a recognised pair, paired with another row in one step (issue #227)

    /** Rows 1 and 2 are a recognised pair (each names the other's account); row 3 is a free row on the company account. */
    private void recognisedPairAndAFreeRow() {
        tx(1, 1, "2026-03-10", -10000, S);
        tx(2, 2, "2026-03-11", 10000, P);
        tx(3, 3, "2026-03-12", 10000, null);
        transfers.recognise();
        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
    }

    @Test
    void aRowInARecognisedPairIsPairedWithAnotherRowInOneStepAndTheOldPartnerIsLookedAtAgain() {
        recognisedPairAndAFreeRow();
        assertThat(transfers.candidates(1).stream().map(TransferCandidate::id)).containsExactly(3L);

        transfers.pairByHand(1, 3);

        assertThat(with(1)).isEqualTo(3L);
        assertThat(with(3)).isEqualTo(1L);
        assertThat(choice(1)).isEqualTo("transfer");
        assertThat(choice(3)).isEqualTo("transfer");
        assertThat(choiceWith(1)).isEqualTo(3L);
        assertThat(choiceWith(3)).isEqualTo(1L);
        assertThat(with(2)).as("the old partner points at nobody").isNull();
        assertThat(choice(2)).as("and carries no decision of the owner").isNull();
        // It names an own account, so recognition makes it a transfer without a pair again; the pair of the owner stays.
        assertThat(isTransfer(2)).isTrue();
        assertThat(transfers.transfer(2).kind()).isEqualTo(Transfer.Kind.OWN_ACCOUNT);
        assertThat(transfers.recognise()).isZero();
        assertThat(with(1)).isEqualTo(3L);
        assertThat(transfers.transfer(1).kind()).isEqualTo(Transfer.Kind.HAND_PAIRED);
    }

    @Test
    void theOldPartnerOfARecognisedPairWithNoIbanEvidenceCountsAgainAfterwards() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-11", 10000, P);
        tx(3, 3, "2026-03-12", -10000, null);
        transfers.recognise();
        assertThat(with(1)).isEqualTo(2L);

        transfers.pairByHand(2, 3);

        assertThat(with(2)).isEqualTo(3L);
        assertThat(isTransfer(1)).as("it names no account and has no other row to pair with: it counts again").isFalse();
        assertThat(with(1)).isNull();
        assertThat(choice(1)).isNull();
    }

    @Test
    void aPairTheOwnerMadeIsNeverReplacedInPassingAndAFreeRowIsRequiredAsTheOtherSide() {
        recognisedPairAndAFreeRow();
        tx(4, 1, "2026-03-20", -5000, null);
        tx(5, 2, "2026-03-21", 5000, null);
        transfers.pairByHand(4, 5);
        tx(6, 3, "2026-03-20", 5000, null);

        assertNothingStoredBy(() -> transfers.pairByHand(4, 6), TransferException.Reason.IN_PAIR);
        assertNothingStoredBy(() -> transfers.pairByHand(6, 4), TransferException.Reason.IN_PAIR);
        assertNothingStoredBy(() -> transfers.pairByHand(5, 6), TransferException.Reason.IN_PAIR);
        assertNothingStoredBy(() -> transfers.pairByHand(3, 1), TransferException.Reason.IN_PAIR);
        assertNothingStoredBy(() -> transfers.pairByHand(1, 2), TransferException.Reason.IN_PAIR);
        assertThat(transfers.candidates(4)).isEmpty();
        assertThat(with(4)).isEqualTo(5L);
        assertThat(with(1)).isEqualTo(2L);
    }

    @Test
    void aPairWhereOnlyThePartnerCarriesTheOwnersChoiceIsNotBrokenByARePair() {
        recognisedPairAndAFreeRow();
        // Inconsistent restored data: only row 2 of the pair 1-2 has the owner's choice.
        jdbc.sql("insert into transfer_choice (transaction_id, choice, with_transaction_id, set_at) values (2, 'transfer', 1, '2026-06-02T10:00:00Z')")
                .update();

        assertThat(transfers.candidates(1)).isEmpty();
        assertNothingStoredBy(() -> transfers.pairByHand(1, 3), TransferException.Reason.IN_PAIR);
        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
        assertThat(choice(2)).isEqualTo("transfer");
        assertThat(choice(1)).isNull();
        assertThat(with(3)).isNull();
    }

    @Test
    void aRePairStillWorksWhenTheOldPartnerHasNoChoice() {
        recognisedPairAndAFreeRow();

        assertThat(transfers.candidates(1)).hasSize(1);
        transfers.pairByHand(1, 3);

        assertThat(with(1)).isEqualTo(3L);
    }

    @Test
    void aFailingRecognitionAfterARePairLeavesThePairSavedAndThePartnerIsRecognisedAtOnceByTheSafeCall() {
        boolean[] fail = {true};
        TransferService failing = new TransferService(jdbc, CLOCK, new DataSourceTransactionManager(dataSource)) {
            @Override
            public synchronized int recognise() {
                if (fail[0]) {
                    throw new IllegalStateException("simulated failure");
                }
                return super.recognise();
            }
        };
        recognisedPairAndAFreeRow();

        failing.pairByHand(1, 3);

        assertThat(with(1)).isEqualTo(3L);
        assertThat(with(3)).isEqualTo(1L);
        assertThat(choice(1)).isEqualTo("transfer");
        assertThat(with(2)).as("the freed partner is not looked at yet").isNull();
        assertThat(isTransfer(2)).isFalse();

        fail[0] = false;
        transfers.recogniseAfterChange();

        assertThat(isTransfer(2)).as("recognised on the next run").isTrue();
        assertThat(with(1)).isEqualTo(3L);
    }

    @Test
    void aProposalIsNeverConfirmedOverARowThatSitsInAPairNow() {
        recognisedPairAndAFreeRow();

        assertNothingStoredBy(() -> transfers.pairProposal(1, 3), TransferException.Reason.IN_PAIR);
        assertThat(with(1)).isEqualTo(2L);

        tx(4, 1, "2026-03-20", -7000, null);
        tx(5, 2, "2026-03-21", 7000, null);
        transfers.pairProposal(4, 5);
        assertThat(with(4)).isEqualTo(5L);
    }

    @Test
    void rePairingIsRefusedWhenTheFreedRowWouldShowAChoiceOfAnotherScope() {
        recognisedPairAndAFreeRow();
        jdbc.sql("insert into category (name, scope, created_at) values ('Only for the company', 'business', '2026-06-01T10:00:00Z')").update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) select 2, id, '2026-06-02T10:00:00Z' from category where name = 'Only for the company'")
                .update();

        assertThatThrownBy(() -> transfers.pairByHand(1, 3)).isInstanceOfSatisfying(TransferException.class, e -> {
            assertThat(e.reason()).isEqualTo(TransferException.Reason.SCOPE_CHOICE);
            assertThat(e.blocking()).containsExactly(2L);
        });
        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(3)).isNull();
        assertThat(choice(1)).isNull();
        assertThat(rows("transfer_choice")).isZero();
    }

    @Test
    void rePairingWritesNoAmountOrNameToTheLog() {
        LogCapture log = LogCapture.open();
        try (log) {
            recognisedPairAndAFreeRow();
            transfers.pairByHand(1, 3);
        }

        assertThat(log.list).isNotEmpty();
        for (ILoggingEvent event : log.list) {
            assertThat(event.getFormattedMessage()).doesNotContain(S).doesNotContain(P).doesNotContain("10000").doesNotContain("Everyday");
        }
    }

    @Test
    void pairingByHandReplacesAnEarlierChoiceAndTheEarlierPartnerKeepsItsOwn() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        tx(3, 3, "2026-03-12", 10000, null);
        transfers.markNotTransfer(1);
        transfers.markTransfer(3);

        transfers.pairByHand(1, 2);

        assertThat(choice(1)).isEqualTo("transfer");
        assertThat(choiceWith(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
        // a one-sided hand transfer can be paired too, and it is a different row's partner now
        transfers.undoChoice(1);
        transfers.pairByHand(1, 3);
        assertThat(with(3)).isEqualTo(1L);
        assertThat(transfers.transfer(3).crossesScope()).as("between private and business, by hand").isTrue();
        assertThat(transfers.transfer(3).kind()).isEqualTo(Transfer.Kind.HAND_PAIRED);
    }

    @Test
    void notATransferFreesAHandPairAndLetTheDashboardDecideUnpairsIt() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        transfers.pairByHand(1, 2);

        transfers.markNotTransfer(1);

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
        assertThat(choice(1)).isEqualTo("not_transfer");
        assertThat(choice(2)).isEqualTo("not_transfer");
        assertThat(choiceWith(2)).isEqualTo(1L);

        transfers.pairByHand(1, 2);
        transfers.undoChoice(2);

        assertThat(rows("transfer_choice")).isZero();
        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
        assertThat(with(1)).isNull();
        assertThat(transfers.proposals()).hasSize(1);
    }

    @Test
    void aProposalNeedsTwoRowsWithoutAnyIbanOnTwoAccountsWithOppositeAmountsAndNothingElse() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        // every one of these leaves a pair out
        tx(11, 1, "2026-03-10", -20000, null);
        tx(12, 2, "2026-03-12", 20000, SHOP);        // an IBAN on one side
        tx(21, 1, "2026-03-10", -30000, S);
        tx(22, 2, "2026-03-12", 30000, null);        // recognised already
        tx(31, 3, "2026-03-10", -40000, null);
        tx(32, 1, "2026-03-12", 40000, null);        // business to private is income
        tx(41, 1, "2026-03-10", -50000, null);
        tx(42, 2, "2026-03-15", 50000, null);        // five days
        tx(51, 1, "2026-03-10", -60000, null);
        tx(52, 2, "2026-03-12", 60000, null);
        transfers.markNotTransfer(52);               // a choice
        tx(61, 1, "2026-03-10", -70000, null);
        tx(62, 1, "2026-03-12", 70000, null);        // one account
        transfers.recognise();

        List<TransferProposal> found = transfers.proposals();

        assertThat(found).hasSize(1);
        assertThat(found.getFirst().outId()).isEqualTo(1L);
        assertThat(found.getFirst().inId()).isEqualTo(2L);
        assertThat(found.getFirst().outAccountName()).isEqualTo("Everyday");
        assertThat(found.getFirst().inAccountName()).isEqualTo("Savings");
        assertThat(found.getFirst().amount().cents()).isEqualTo(10000);
        assertThat(transfers.proposalCount()).isEqualTo(1);
        assertThat(isTransfer(1)).as("a proposal marks nothing").isFalse();
    }

    // ----- proposals by the counterparty name (issue #229)

    private static final String OTHER = "NL80SHOP0000000102";

    /** The savings account has no IBAN in the dashboard: the bank shows its real IBAN, which the dashboard does not know. */
    private void savingsWithoutIban() {
        jdbc.sql("update account set iban = null where id = 2").update();
    }

    private void named(int id, String name) {
        jdbc.sql("update transactions set counterparty_name = ? where id = ?").params(name, id).update();
    }

    @Test
    void aRowWhoseNameIsTheOtherAccountAndWhoseIbanIsUnknownIsProposedAndNothingCountsDifferently() {
        savingsWithoutIban();
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, null);

        assertThat(transfers.recognise()).as("recognition does not use names").isZero();
        List<TransferProposal> found = transfers.proposals();

        assertThat(found).hasSize(1);
        assertThat(found.getFirst().outId()).isEqualTo(1L);
        assertThat(found.getFirst().inId()).isEqualTo(2L);
        assertThat(transfers.inProposals(List.of(1L, 2L))).containsExactlyInAnyOrder(1L, 2L);
        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
    }

    @Test
    void theNameOfTheIncomingRowCountsToo() {
        savingsWithoutIban();
        account(7, "Wallet", "private", "current", null);
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 7, "2026-03-11", 10000, OTHER);
        named(2, "Everyday");
        jdbc.sql("update account set iban = null where id = 1").update();

        assertThat(proposedIds()).containsExactlyInAnyOrder(1L, 2L);
    }

    @Test
    void aRecognisedOneSidedTransferWhoseIbanIsTheOtherAccountIsProposedAndConfirmingItMakesAHandPair() {
        savingsWithoutIban();
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, P);
        transfers.recognise();
        assertThat(isTransfer(2)).as("one-sided and recognised").isTrue();
        assertThat(with(2)).isNull();

        assertThat(transfers.proposals()).hasSize(1);
        assertThat(transfers.inProposals(allIds())).containsExactlyInAnyOrder(1L, 2L);

        transfers.pairProposal(1, 2);

        assertThat(with(1)).isEqualTo(2L);
        assertThat(with(2)).isEqualTo(1L);
        assertThat(rows("transfer_choice")).isEqualTo(2);
        assertThat(transfers.proposals()).isEmpty();
        assertThat(transfers.recognise()).isZero();
    }

    @Test
    void theNameIsTheWholeNameFoldedAndNeverAPartOfIt() {
        savingsWithoutIban();
        String[] names = {"SAVINGS", " savings ", "Sav\u00edngs", "Savings 2", "", "Everyday savings", null};
        boolean[] expected = {true, true, true, false, false, false, false};
        for (int i = 0; i < names.length; i++) {
            tx(10 + i, 1, "2026-03-10", -(1000L * (i + 1)), OTHER);
            named(10 + i, names[i]);
            tx(50 + i, 2, "2026-03-11", 1000L * (i + 1), null);
        }

        for (int i = 0; i < names.length; i++) {
            long out = 10L + i;
            assertThat(transfers.proposals().stream().anyMatch(p -> p.outId() == out)).as("name %s", names[i]).isEqualTo(expected[i]);
        }
    }

    @Test
    void aNameThatTwoAccountsShareNamesNone() {
        savingsWithoutIban();
        account(7, "savings", "private", "savings", null);
        jdbc.sql("update account set archived = 1 where id = 7").update();
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, null);

        assertThat(transfers.proposals()).isEmpty();
        assertThat(transfers.inProposals(allIds())).isEmpty();
    }

    @Test
    void aNameOnlyCountsForAnAccountThatHasNoIbanInTheDashboard() {
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, null);

        assertThat(transfers.proposals()).isEmpty();
    }

    @Test
    void aNameOfAThirdAccountIsNotProposedWithTheOtherRow() {
        savingsWithoutIban();
        account(7, "Wallet", "private", "current", null);
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Wallet");
        tx(2, 2, "2026-03-12", 10000, null);
        tx(3, 7, "2026-03-12", 10000, null);

        assertThat(transfers.proposals().stream().map(TransferProposal::inId).toList()).containsExactly(3L);
        assertThat(transfers.inProposals(allIds())).containsExactlyInAnyOrder(1L, 3L);
    }

    @Test
    void anIbanOfTheListOfOwnIbansBusinessToPrivateTheDistanceAndPendingRowsLeaveByNameOut() {
        savingsWithoutIban();
        listed(OTHER, "private");
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, null);                  // the IBAN is an own one that is no account: not proposed
        tx(11, 3, "2026-03-10", -20000, SHOP);
        named(11, "Savings");
        tx(12, 2, "2026-03-12", 20000, null);                 // business to private is income
        tx(21, 1, "2026-03-10", -30000, SHOP);
        named(21, "Savings");
        tx(22, 2, "2026-03-15", 30000, null);                 // five days
        tx(31, 1, "2026-03-10", -40000, SHOP);
        named(31, "Savings");
        tx(32, 2, "2026-03-12", 40000, null, "pending");      // pending
        tx(41, 1, "2026-03-10", -50000, SHOP);
        named(41, "Savings");
        tx(42, 2, "2026-03-12", 50000, null);                 // the one that is proposed

        assertThat(proposedIds()).containsExactlyInAnyOrder(41L, 42L);
        assertThat(transfers.inProposals(allIds())).isEqualTo(proposedIds());
    }

    @Test
    void aRowOfTheBookkeepingAccountIsNeverProposedByName() {
        savingsWithoutIban();
        bookkeepingAccount();
        tx(1, 5, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, null);

        assertThat(transfers.proposals()).isEmpty();
    }

    @Test
    void twoRowsWithoutAnIbanAreStillProposedWhateverTheirNames() {
        tx(1, 1, "2026-03-10", -10000, null);
        named(1, "Somebody Else");
        tx(2, 2, "2026-03-12", 10000, null);
        named(2, "Nobody");

        assertThat(transfers.proposals()).hasSize(1);
    }

    // ----- a no-IBAN row whose name names a third own account is narrowed (issue #609, changes the #148 rule)

    @Test
    void aRowWithoutAnIbanWhoseNameNamesAThirdOwnAccountIsNotProposedWithAnyMatchingRow() {
        account(7, "Wallet", "private", "current", null);
        tx(1, 1, "2026-03-10", -10000, null);
        named(1, "Wallet");
        tx(2, 2, "2026-03-12", 10000, null); // Savings: the name says the money went to the Wallet, not here
        tx(3, 7, "2026-03-12", 10000, null);

        assertThat(transfers.proposals().stream().map(TransferProposal::inId).toList()).containsExactly(3L);
        assertThat(transfers.inProposals(allIds())).containsExactlyInAnyOrder(1L, 3L);
    }

    @Test
    void theIncomingRowNamingAThirdOwnAccountIsNarrowedToo() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        named(2, "Company"); // arrived from the Company, not from Everyday

        assertThat(transfers.proposals()).isEmpty();
        assertThat(transfers.inProposals(allIds())).isEmpty();
    }

    @Test
    void aNameThatNamesTheOtherSideItsOwnAccountOrNoAccountDoesNotNarrowAnything() {
        tx(1, 1, "2026-03-10", -10000, null);
        named(1, "savings  "); // the other side's account, folded
        tx(2, 2, "2026-03-12", 10000, null);
        named(2, "Savings"); // its own account's name says nothing about where it came from
        assertThat(transfers.proposals()).hasSize(1);

        named(1, "Somebody Else");
        assertThat(transfers.proposals()).hasSize(1);
        named(1, null);
        assertThat(transfers.proposals()).hasSize(1);
    }

    @Test
    void aNameThatTwoAccountsShareNarrowsNothingForARowWithoutAnIban() {
        account(7, "Wallet", "private", "current", null);
        account(8, "Wallet", "private", "current", null);
        tx(1, 1, "2026-03-10", -10000, null);
        named(1, "Wallet");
        tx(2, 2, "2026-03-12", 10000, null);

        assertThat(transfers.proposals()).hasSize(1);
    }

    // ----- why a pair is proposed (issue #611)

    @Test
    void aProposalSaysWhatEachSideSaysAboutTheOther() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        assertThat(transfers.proposals().getFirst().basis())
                .isEqualTo(new TransferProposal.Basis(TransferProposal.Evidence.NOTHING, TransferProposal.Evidence.NOTHING));

        named(1, "Savings"); // a no-IBAN row whose name names the other side (issue #609)
        assertThat(transfers.proposals().getFirst().basis())
                .isEqualTo(new TransferProposal.Basis(TransferProposal.Evidence.NAME, TransferProposal.Evidence.NOTHING));
        assertThat(transfers.rejections()).as("a rejected pair has no basis").isEmpty();
    }

    @Test
    void anUnknownIbanWithTheNameAndARecognisedOneSidedTransferAreSaidApart() {
        savingsWithoutIban();
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, P);
        transfers.recognise();

        assertThat(transfers.proposals().getFirst().basis())
                .isEqualTo(new TransferProposal.Basis(TransferProposal.Evidence.NAME, TransferProposal.Evidence.IBAN));
    }

    @Test
    void aOneSidedTransferIsNeverProposedWithARowThatHasNoIban() {
        // Recognition decides this pair (the IBAN names the account); proposals never reach for it, even before recognition has run.
        tx(1, 1, "2026-03-10", -10000, S);
        jdbc.sql("update transactions set is_transfer = 1 where id = 1").update();
        tx(2, 2, "2026-03-12", 10000, null);

        assertThat(transfers.proposals()).isEmpty();
        assertThat(transfers.inProposals(allIds())).isEmpty();
    }

    @Test
    void aRejectionOfAProposalByNameIsStoredOnceAndProposeAgainBringsItBack() {
        savingsWithoutIban();
        tx(1, 1, "2026-03-10", -10000, OTHER);
        named(1, "Savings");
        tx(2, 2, "2026-03-12", 10000, null);

        transfers.rejectProposal(1, 2);
        transfers.rejectProposal(1, 2);

        assertThat(rows("transfer_rejection")).isEqualTo(1);
        assertThat(transfers.proposals()).isEmpty();
        assertThat(transfers.inProposals(allIds())).isEmpty();
        transfers.undoRejection(1, 2);
        assertThat(transfers.proposals()).hasSize(1);
    }

    @Test
    void theRowsOfAListThatAreProposedStayTheRowsOfTheProposalsWhenNamesAreInTheMix() {
        savingsWithoutIban();
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);                  // no IBAN at all
        tx(11, 1, "2026-03-10", -20000, OTHER);
        named(11, "Savings");
        tx(12, 2, "2026-03-12", 20000, null);                 // by name
        tx(21, 1, "2026-03-10", -30000, OTHER);
        named(21, "Savings");
        tx(22, 2, "2026-03-12", 30000, P);                    // recognised one side
        tx(31, 1, "2026-03-10", -40000, OTHER);
        named(31, "Somebody Else");
        tx(32, 2, "2026-03-12", 40000, null);                 // the name names nothing
        tx(41, 1, "2026-03-10", -50000, OTHER);
        named(41, "Savings");
        tx(42, 2, "2026-03-12", 50000, null);                 // by name, then rejected
        transfers.recognise();
        transfers.rejectProposal(41, 42);

        assertThat(proposedIds()).containsExactlyInAnyOrder(1L, 2L, 11L, 12L, 21L, 22L);
        assertThat(transfers.inProposals(allIds())).isEqualTo(proposedIds());
        assertThat(transfers.inProposals(List.of(12L, 32L, 42L))).containsExactly(12L);
    }

    // ----- which rows of a list are proposed (issue #228)

    private java.util.Set<Long> proposedIds() {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (TransferProposal p : transfers.proposals()) {
            ids.add(p.outId());
            ids.add(p.inId());
        }
        return ids;
    }

    private List<Long> allIds() {
        return jdbc.sql("select id from transactions order by id").query(Long.class).list();
    }

    @Test
    void theRowsOfAListThatAreProposedAreExactlyTheRowsOfTheProposals() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);
        tx(3, 2, "2026-03-13", 10000, null);         // a second match of row 1
        tx(11, 1, "2026-03-10", -20000, null);
        tx(12, 2, "2026-03-12", 20000, SHOP);        // an IBAN on one side
        tx(21, 1, "2026-03-10", -30000, S);
        tx(22, 2, "2026-03-12", 30000, null);        // recognised already
        tx(31, 3, "2026-03-10", -40000, null);
        tx(32, 1, "2026-03-12", 40000, null);        // business to private is income
        tx(41, 1, "2026-03-10", -50000, null);
        tx(42, 2, "2026-03-15", 50000, null);        // five days
        tx(51, 1, "2026-03-10", -60000, null);
        tx(52, 2, "2026-03-12", 60000, null);
        transfers.markNotTransfer(52);               // a choice
        tx(61, 1, "2026-03-10", -70000, null);
        tx(62, 1, "2026-03-12", 70000, null);        // one account
        tx(71, 1, "2026-03-10", -80000, null);
        tx(72, 2, "2026-03-12", 80000, null, "pending");
        tx(81, 3, "2026-03-10", -90000, null);
        tx(82, 2, "2026-03-12", 90000, null);        // business to private: income, and a rejected pair next
        tx(91, 2, "2026-03-10", -95000, null);
        tx(92, 3, "2026-03-12", 95000, null);        // private to business: proposed
        tx(93, 1, "2026-03-10", -96000, null);
        tx(94, 2, "2026-03-12", 96000, null);        // proposed, then rejected
        transfers.recognise();
        transfers.rejectProposal(93, 94);

        assertThat(proposedIds()).containsExactlyInAnyOrder(1L, 2L, 3L, 91L, 92L);
        assertThat(transfers.inProposals(allIds())).isEqualTo(proposedIds());
        assertThat(transfers.inProposals(List.of(2L, 11L, 93L, 94L, 99999L))).containsExactly(2L);
        assertThat(transfers.inProposals(List.of())).isEmpty();
        assertThat(transfers.inProposals(List.of(1L, 1L))).containsExactly(1L);

        transfers.undoRejection(93, 94);
        assertThat(transfers.inProposals(allIds())).isEqualTo(proposedIds()).contains(93L, 94L);
        transfers.pairByHand(1, 3);
        assertThat(transfers.inProposals(allIds())).isEqualTo(proposedIds()).doesNotContain(1L, 2L, 3L);
    }

    @Test
    void aLargeListIsAnsweredInChunksAndStaysTheSameAsTheProposals() {
        for (int i = 0; i < 600; i++) {
            tx(1000 + i, 1, "2026-03-10", -(100 + i), null);
            tx(2000 + i, 2, "2026-03-11", 100 + i, null);
        }
        tx(3000, 1, "2026-03-10", -9, null);

        assertThat(transfers.inProposals(allIds())).hasSize(1200).isEqualTo(proposedIds()).doesNotContain(3000L);
    }

    @Test
    void oneOutgoingRowWithTwoMatchesIsProposedTwiceAndConfirmingOneRemovesTheOther() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-11", 10000, null);
        tx(3, 2, "2026-03-12", 10000, null);

        assertThat(transfers.proposals().stream().map(TransferProposal::inId).toList()).containsExactly(2L, 3L);

        transfers.pairByHand(1, 3);

        assertThat(transfers.proposals()).isEmpty();
    }

    @Test
    void aRejectionIsStoredOncePerPairHidesTheProposalAndCanBeTakenBack() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-12", 10000, null);

        transfers.rejectProposal(1, 2);
        transfers.rejectProposal(1, 2);

        assertThat(rows("transfer_rejection")).isEqualTo(1);
        assertThat(transfers.proposals()).isEmpty();
        assertThat(isTransfer(1)).isFalse();
        assertThat(transfers.rejections()).hasSize(1);
        assertThat(transfers.rejections().getFirst().outAccountName()).isEqualTo("Everyday");
        assertThat(transfers.recognise()).isZero();
        assertThat(rows("transfer_rejection")).isEqualTo(1);

        transfers.undoRejection(1, 2);

        assertThat(rows("transfer_rejection")).isZero();
        assertThat(transfers.proposals()).hasSize(1);
        transfers.undoRejection(1, 2);
    }

    @Test
    void onlyACurrentProposalCanBeRejected() {
        tx(1, 1, "2026-03-10", -10000, null);
        tx(2, 2, "2026-03-15", 10000, null);

        assertThatThrownBy(() -> transfers.rejectProposal(1, 2)).isInstanceOfSatisfying(TransferException.class,
                e -> assertThat(e.reason()).isEqualTo(TransferException.Reason.NOT_A_CANDIDATE));
        assertThat(rows("transfer_rejection")).isZero();
    }

    @Test
    void theHandActionsLogNoAmountIbanOrName() {
        LogCapture log = LogCapture.open();
        try (log) {
            tx(1, 1, "2026-03-10", -123456, null);
            tx(2, 2, "2026-03-12", 123456, null);
            tx(3, 1, "2026-03-10", -777, SHOP);
            transfers.proposals();
            transfers.rejectProposal(1, 2);
            transfers.undoRejection(1, 2);
            transfers.candidates(1);
            transfers.pairByHand(1, 2);
            try {
                transfers.pairByHand(1, 3);
            } catch (TransferException expected) {
                // refused, and the refusal logs nothing either
            }
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain(S, P, SHOP, "1234", "777", "Savings", "Everyday");
        assertThat(log.list).as("the log was captured").isNotEmpty();
    }

    // ----- the private expenses of the bookkeeping tool (issue #296)

    private static final String LISTED_BUSINESS = "NL00XMPL0000000008";

    private void bookkeepingAccount() {
        account(5, "Cash book", "private", "current", null);
        jdbc.sql("update account set source = 'bookkeeping' where id = 5").update();
    }

    private void listed(String iban, String scope) {
        jdbc.sql("insert into own_iban (iban, name, scope, created_at) values (?, 'Listed account', ?, '2026-06-01T10:00:00Z')").params(iban, scope).update();
    }

    @Test
    void anExpenseOfTheBookkeepingToolToAnOwnIbanIsAOneSidedTransferWhateverTheSignAndTheScope() {
        bookkeepingAccount();
        listed(LISTED_BUSINESS, "business");
        jdbc.sql("update account set archived = 1 where id = 4").update();
        tx(1, 5, "2026-03-10", -10000, P);              // to a private account
        tx(2, 5, "2026-03-10", -5000, S);               // to another private account
        tx(3, 5, "2026-03-10", -2500, B);               // to a business account
        tx(4, 5, "2026-03-10", 700, B);                 // a refund from a business account
        tx(5, 5, "2026-03-10", -4000, LISTED_BUSINESS); // to an entry of the list of own IBANs
        tx(6, 5, "2026-03-10", -100, L);                // to an archived account
        tx(7, 5, "2026-03-10", -1234, SHOP);            // a purchase
        tx(8, 5, "2026-03-10", -1234, null);            // no IBAN: a purchase
        tx(9, 5, "2026-03-10", 0, P);                   // nothing moved

        transfers.recognise();

        for (int id : new int[] {1, 2, 3, 4, 5, 6}) {
            assertThat(isTransfer(id)).as("row %d", id).isTrue();
            assertThat(with(id)).as("row %d has no pair", id).isNull();
        }
        for (int id : new int[] {7, 8, 9}) {
            assertThat(isTransfer(id)).as("row %d", id).isFalse();
        }
        assertThat(transfers.transfer(1).kind()).isEqualTo(Transfer.Kind.OWN_ACCOUNT);
        assertThat(transfers.transfer(5).kind()).isEqualTo(Transfer.Kind.OWN_IBAN);
        assertThat(transfers.transfer(7)).isNull();
    }

    @Test
    void anExpenseIsNeverPairedWithAnIncomingBankRowAndNeverOfferedAsACandidateOrAProposal() {
        bookkeepingAccount();
        tx(1, 5, "2026-03-10", -10000, P);
        tx(2, 1, "2026-03-10", 10000, null);   // a private incoming row of the same amount, without any IBAN: income
        tx(3, 5, "2026-03-10", -7000, null);   // an expense with no IBAN ...
        tx(4, 2, "2026-03-10", 7000, null);    // ... and an incoming row on another account
        tx(5, 2, "2026-03-10", -8000, null);
        tx(6, 5, "2026-03-10", 8000, P);       // a refund that names an own account

        transfers.recognise();

        assertThat(isTransfer(1)).isTrue();
        assertThat(with(1)).isNull();
        assertThat(isTransfer(2)).isFalse();
        assertThat(isTransfer(3)).isFalse();
        assertThat(isTransfer(4)).isFalse();
        assertThat(isTransfer(5)).isFalse();
        assertThat(isTransfer(6)).isTrue();
        assertThat(with(6)).isNull();
        for (int id : new int[] {1, 2, 3, 4, 5, 6}) {
            assertThat(transfers.candidates(id).stream().map(TransferCandidate::id)).as("candidates of %d", id).doesNotContain(1L, 3L, 6L);
        }
        assertThat(transfers.candidates(1)).isEmpty();
        assertThat(transfers.proposals()).as("neither side of a bookkeeping row is proposed").isEmpty();
    }

    @Test
    void theHandActionsStayRefusedOnAnExpenseOfTheBookkeepingTool() {
        bookkeepingAccount();
        tx(1, 5, "2026-03-10", -10000, P);
        tx(2, 1, "2026-03-10", 10000, null);
        transfers.recognise();

        assertNothingStoredBy(() -> transfers.markTransfer(1), TransferException.Reason.BOOKKEEPING);
        assertNothingStoredBy(() -> transfers.markNotTransfer(1), TransferException.Reason.BOOKKEEPING);
        assertNothingStoredBy(() -> transfers.undoChoice(1), TransferException.Reason.BOOKKEEPING);
        assertNothingStoredBy(() -> transfers.pairByHand(2, 1), TransferException.Reason.BOOKKEEPING);
        assertThat(isTransfer(1)).isTrue();
    }

    @Test
    void recognitionFollowsTheOwnIbansAndTheAccountsAndBackAgain() {
        bookkeepingAccount();
        tx(1, 5, "2026-03-10", -10000, "NL00XMPL0000000009");
        transfers.recognise();
        assertThat(isTransfer(1)).isFalse();

        listed("NL00XMPL0000000009", "private");
        assertThat(transfers.recognise()).isEqualTo(1);
        assertThat(isTransfer(1)).isTrue();

        jdbc.sql("delete from own_iban").update();
        assertThat(transfers.recognise()).isEqualTo(1);
        assertThat(isTransfer(1)).isFalse();

        account(6, "New account", "private", "current", "NL00XMPL0000000009");
        transfers.recogniseAfterChange();
        assertThat(isTransfer(1)).isTrue();

        jdbc.sql("update account set iban = 'NL00XMPL0000000010' where id = 6").update();
        transfers.recogniseAfterChange();
        assertThat(isTransfer(1)).isFalse();
        assertThat(transfers.recognise()).as("nothing more to change").isZero();
    }
}
