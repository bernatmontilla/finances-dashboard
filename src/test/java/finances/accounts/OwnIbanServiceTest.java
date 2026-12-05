package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The list of own IBANs without an account and what it does to transfer recognition (issue #149). Fictional data only. */
class OwnIbanServiceTest {

    private static final String P = "NL51XMPL0000000001";
    private static final String S = "NL24XMPL0000000002";
    private static final String B = "NL94XMPL0000000003";
    private static final String L = "NL67XMPL0000000004";
    private static final String SHOP = "NL10SHOP0000000101";

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-20T10:00:00Z"), ZoneOffset.UTC);

    private JdbcClient jdbc;
    private TransferService transfers;
    private OwnIbanService ownIbans;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        transfers = new TransferService(jdbc, CLOCK, manager);
        ownIbans = new OwnIbanService(jdbc, CLOCK, manager, transfers);
        account(1, "Everyday", "private", "current", P);
        account(3, "Company", "business", "current", B);
        account(5, "No IBAN", "private", "current", null);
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

    private long entries() {
        return jdbc.sql("select count(*) from own_iban").query(Long.class).single();
    }

    // ----- the list

    @Test
    void anIbanIsStoredCompactAndUpperCaseWithItsNameAndScope() {
        OwnIban added = ownIbans.add(" nl67 xmpl 0000 0000 04 ", "  Old savings ", Scope.PRIVATE);

        assertThat(added.iban()).isEqualTo(L);
        assertThat(added.name()).isEqualTo("Old savings");
        assertThat(added.scope()).isEqualTo(Scope.PRIVATE);
        assertThat(added.isAccount()).isFalse();
        assertThat(ownIbans.list()).containsExactly(added);
    }

    @Test
    void theSameIbanTwiceIsRefusedWhateverItsSpacingAndNothingMoreIsStored() {
        ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThatThrownBy(() -> ownIbans.add("nl67xmpl0000000004", "Again", Scope.BUSINESS)).isInstanceOfSatisfying(OwnIbanException.class,
                e -> assertThat(e.reason()).isEqualTo(OwnIbanException.Reason.IBAN_TAKEN));
        assertThat(entries()).isEqualTo(1);
    }

    @Test
    void anInvalidIbanABlankNameAndTheIbanOfAnAccountAreRefusedAndStoreNothing() {
        account(6, "Archived", "private", "savings", S);
        jdbc.sql("update account set archived = 1 where id = 6").update();

        assertReason(OwnIbanException.Reason.IBAN_INVALID, () -> ownIbans.add("not an iban", "Old savings", Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.IBAN_INVALID, () -> ownIbans.add("  ", "Old savings", Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.IBAN_INVALID, () -> ownIbans.add(null, "Old savings", Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.NAME_EMPTY, () -> ownIbans.add(L, "   ", Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.NAME_EMPTY, () -> ownIbans.add(L, null, Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.NAME_TOO_LONG, () -> ownIbans.add(L, "x".repeat(101), Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.SCOPE_INVALID, () -> ownIbans.add(L, "Old savings", null));
        assertReason(OwnIbanException.Reason.ACCOUNT_IBAN, () -> ownIbans.add(P, "Mine", Scope.PRIVATE));
        assertReason(OwnIbanException.Reason.ACCOUNT_IBAN, () -> ownIbans.add("nl24 xmpl 0000 0000 02", "Archived", Scope.PRIVATE));
        assertThat(entries()).isZero();
    }

    private static void assertReason(OwnIbanException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(OwnIbanException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void removingAnEntryAndRemovingAnUnknownOne() {
        OwnIban added = ownIbans.add(L, "Old savings", Scope.PRIVATE);

        ownIbans.remove(added.id());

        assertThat(entries()).isZero();
        assertReason(OwnIbanException.Reason.NOT_FOUND, () -> ownIbans.remove(added.id()));
    }

    @Test
    void anEntryIsEditedInPlaceTheIbanAndTheIdStayAndNothingStoredTwice() {
        OwnIban added = ownIbans.add(L, "Old savings", Scope.PRIVATE);

        OwnIban changed = ownIbans.update(added.id(), "  Rainy day  ", Scope.PRIVATE);

        assertThat(changed.id()).isEqualTo(added.id());
        assertThat(changed.iban()).isEqualTo(L);
        assertThat(changed.name()).isEqualTo("Rainy day");
        assertThat(entries()).isEqualTo(1);
        assertThat(jdbc.sql("select created_at from own_iban").query(String.class).single()).isEqualTo(CLOCK.instant().toString());
        assertThat(ownIbans.update(added.id(), "Rainy day", Scope.PRIVATE)).isEqualTo(changed);
    }

    @Test
    void anEditThatIsRefusedStoresNothingAndAnUnknownEntryIsNotFound() {
        OwnIban added = ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertReason(OwnIbanException.Reason.NAME_EMPTY, () -> ownIbans.update(added.id(), "  ", Scope.BUSINESS));
        assertReason(OwnIbanException.Reason.NAME_TOO_LONG, () -> ownIbans.update(added.id(), "x".repeat(101), Scope.BUSINESS));
        assertReason(OwnIbanException.Reason.SCOPE_INVALID, () -> ownIbans.update(added.id(), "Rainy day", null));
        assertReason(OwnIbanException.Reason.NOT_FOUND, () -> ownIbans.update(added.id() + 1, "Rainy day", Scope.PRIVATE));

        OwnIban same = ownIbans.list().getFirst();
        assertThat(same.name()).isEqualTo("Old savings");
        assertThat(same.scope()).isEqualTo(Scope.PRIVATE);
    }

    @Test
    void theNewNameShowsOnTheTransferAndTheNewScopeChangesWhatIsIncomeAtOnce() {
        tx(1, 3, "2026-03-02", -10000, L); // business account pays the entry
        OwnIban added = ownIbans.add(L, "Old savings", Scope.BUSINESS);
        assertThat(isTransfer(1)).isTrue();
        assertThat(transfers.transfer(1).ownAccountName()).isEqualTo("Old savings");

        ownIbans.update(added.id(), "Rainy day", Scope.BUSINESS);
        assertThat(transfers.transfer(1).ownAccountName()).isEqualTo("Rainy day");
        assertThat(isTransfer(1)).isTrue();

        ownIbans.update(added.id(), "Rainy day", Scope.PRIVATE); // business to a private entry is income
        assertThat(isTransfer(1)).isFalse();

        ownIbans.update(added.id(), "Rainy day", Scope.BUSINESS);
        assertThat(isTransfer(1)).isTrue();
    }

    @Test
    void whatTheOwnerDecidedIsNeverChangedByEditingAnEntry() {
        tx(1, 3, "2026-03-02", -10000, L);
        OwnIban added = ownIbans.add(L, "Old savings", Scope.BUSINESS);
        transfers.markNotTransfer(1);

        ownIbans.update(added.id(), "Rainy day", Scope.PRIVATE);

        assertThat(isTransfer(1)).isFalse();
        assertThat(jdbc.sql("select choice from transfer_choice where transaction_id = 1").query(String.class).single()).isEqualTo("not_transfer");
    }

    // ----- recognition

    @Test
    void anOutgoingRowNamingAnEntryBecomesATransferWithoutAPairAtOnceAndAnIncomingOneToo() {
        tx(1, 1, "2026-03-02", -10000, L);
        tx(2, 1, "2026-03-09", 2500, L);
        assertThat(isTransfer(1)).isFalse();

        ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThat(isTransfer(1)).isTrue();
        assertThat(isTransfer(2)).isTrue();
        assertThat(jdbc.sql("select count(*) from transactions where transfer_with is not null").query(Long.class).single()).isZero();
        Transfer out = transfers.transfer(1);
        assertThat(out.kind()).isEqualTo(Transfer.Kind.OWN_IBAN);
        assertThat(out.ownAccountName()).isEqualTo("Old savings");
        assertThat(out.crossesScope()).isFalse();
        assertThat(out.isTransferKind()).isTrue();
        assertThat(out.isByHand()).isFalse();
        assertThat(transfers.transfer(2).ownAccountName()).isEqualTo("Old savings");

        ownIbans.remove(ownIbans.list().getFirst().id());

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
        assertThat(transfers.transfer(1)).isNull();
    }

    @Test
    void theIbanInLowerCaseAndWithSpacesIsRecognisedToo() {
        tx(1, 1, "2026-03-02", -10000, "nl67 xmpl 0000 0000 04");

        ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThat(isTransfer(1)).isTrue();
    }

    @Test
    void theScopeOfTheEntryDecidesWhatIsIncome() {
        tx(1, 3, "2026-03-02", -10000, L); // business account pays a private entry: income of the owner
        tx(2, 1, "2026-03-02", 10000, S); // private account receives from a business entry: income
        tx(3, 1, "2026-03-02", -20000, B + "9"); // not an IBAN of the list at all
        tx(4, 1, "2026-03-03", -30000, "NL53SHOP0000000103"); // private account pays a business entry
        tx(5, 3, "2026-03-03", -40000, "NL53SHOP0000000103"); // business to business: a transfer
        ownIbans.add(L, "Old private", Scope.PRIVATE);
        ownIbans.add(S, "Old business", Scope.BUSINESS);
        ownIbans.add("NL53SHOP0000000103", "Business savings", Scope.BUSINESS);

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
        assertThat(isTransfer(3)).isFalse();
        assertThat(isTransfer(4)).isTrue();
        assertThat(transfers.transfer(4).crossesScope()).isTrue();
        assertThat(isTransfer(5)).isTrue();
        assertThat(transfers.transfer(5).crossesScope()).isFalse();
    }

    @Test
    void aPendingRowIsNeverATransferAndARowOfTheBookkeepingAccountIsOneSided() {
        account(7, "Private expenses", "private", "current", null);
        jdbc.sql("update account set source = 'bookkeeping' where id = 7").update();
        tx(1, 1, "2026-03-02", -10000, L, "pending");
        tx(2, 7, "2026-03-02", -10000, L);

        ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThat(isTransfer(1)).isFalse();
        // Changed by issue #296: an expense of the bookkeeping tool paid to an own IBAN is money moved between own accounts (never paired).
        assertThat(isTransfer(2)).isTrue();
    }

    @Test
    void whatTheOwnerDecidedIsNeverChangedByTheList() {
        tx(1, 1, "2026-03-02", -10000, L);
        tx(2, 1, "2026-03-03", -20000, L);
        tx(3, 1, "2026-03-04", -30000, null);
        transfers.markNotTransfer(1);
        transfers.markTransfer(3);

        OwnIban added = ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThat(isTransfer(1)).as("said not a transfer").isFalse();
        assertThat(transfers.transfer(1).kind()).isEqualTo(Transfer.Kind.NOT_TRANSFER);
        assertThat(isTransfer(2)).isTrue();
        assertThat(isTransfer(3)).as("marked by hand").isTrue();

        ownIbans.remove(added.id());

        assertThat(isTransfer(1)).isFalse();
        assertThat(isTransfer(2)).isFalse();
        assertThat(isTransfer(3)).isTrue();
        assertThat(transfers.transfer(3).kind()).isEqualTo(Transfer.Kind.HAND);
    }

    @Test
    void aRowNamingAnEntryIsNeverPairedWithAnOppositeRowOnAnotherOwnAccount() {
        tx(1, 1, "2026-03-02", -10000, L);
        tx(2, 5, "2026-03-03", 10000, null);
        ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThat(isTransfer(1)).isTrue();
        assertThat(isTransfer(2)).isFalse();
        assertThat(jdbc.sql("select count(*) from transactions where transfer_with is not null").query(Long.class).single()).isZero();
    }

    @Test
    void anAccountWithTheIbanAlwaysWinsOverTheEntry() {
        tx(1, 1, "2026-03-02", -10000, L);
        tx(2, 5, "2026-03-03", 10000, null);
        ownIbans.add(L, "Old savings", Scope.PRIVATE);
        assertThat(isTransfer(2)).isFalse();

        jdbc.sql("update account set iban = ? where id = 5").param(L).update();
        transfers.recognise();

        assertThat(transfers.transfer(1).kind()).isEqualTo(Transfer.Kind.PAIRED);
        assertThat(isTransfer(2)).isTrue();
        assertThat(ownIbans.list().getFirst().isAccount()).isTrue();
    }

    @Test
    void recognisingTwiceChangesNothingTheSecondTime() {
        tx(1, 1, "2026-03-02", -10000, L);
        ownIbans.add(L, "Old savings", Scope.PRIVATE);

        assertThat(transfers.recognise()).isZero();
        assertThat(transfers.recognise()).isZero();
    }

    @Test
    void theEntryAndTheDeliveriesAreNeverWrittenByRecognition() {
        tx(1, 1, "2026-03-02", -10000, L);
        ownIbans.add(L, "Old savings", Scope.PRIVATE);
        long before = entries();

        transfers.recognise();
        transfers.undoChoice(1);

        assertThat(entries()).isEqualTo(before);
    }

    @Test
    void noIbanOrNameIsWrittenToTheLog() {
        LogCapture log = LogCapture.open();
        try (log) {
            tx(1, 1, "2026-03-02", -123456, L);
            tx(2, 1, "2026-03-03", -777, SHOP);
            OwnIban added = ownIbans.add(L, "Old savings", Scope.PRIVATE);
            assertReason(OwnIbanException.Reason.IBAN_TAKEN, () -> ownIbans.add(L, "Old savings", Scope.PRIVATE));
            ownIbans.update(added.id(), "Rainy day", Scope.BUSINESS);
            ownIbans.remove(added.id());
        }

        assertThat(log.list).isNotEmpty();
        for (ILoggingEvent event : log.list) {
            String text = event.getFormattedMessage();
            assertThat(text).doesNotContain(L).doesNotContain("Old savings").doesNotContain("Rainy day").doesNotContain("1234").doesNotContain("123456").doesNotContain(SHOP);
        }
    }
}
