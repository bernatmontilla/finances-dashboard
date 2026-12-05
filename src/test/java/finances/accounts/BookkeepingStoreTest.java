package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.Money;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * The account and the store of the private-expenses source (issue #117) on a real, migrated SQLite file, without the web layer:
 * what is stored and how a changed, a missing and a returning expense is handled, the guard, and that the account is left out of
 * everything that assumes a balance, a bank link or a transfer. Fictional data only.
 */
class BookkeepingStoreTest {

    private static final LocalDate FROM = LocalDate.of(2026, 9, 1);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);

    private JdbcClient jdbc;
    private AccountService accounts;
    private TransactionService transactions;
    private TransferService transfers;
    private FixedCostService fixedCosts;
    private Account everyday;
    private Account bookkeeping;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        transfers = new TransferService(jdbc, CLOCK, manager);
        fixedCosts = new FixedCostService(jdbc, CLOCK, accounts, transactions);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        bookkeeping = accounts.ensureBookkeepingAccount();
    }

    private static DeliveredTransaction expense(String id, String day, long spentCents, String counterparty, String description) {
        return new DeliveredTransaction(LocalDate.parse(day), null, Math.negateExact(spentCents), "EUR", counterparty, null, description,
                TransactionStatus.BOOKED, id, "{\"id\":\"" + id + "\"}");
    }

    private BookkeepingDeliveryReport deliver(Removal removal, DeliveredTransaction... batch) {
        return transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(batch), FROM, removal);
    }

    private BookkeepingDeliveryReport deliver(DeliveredTransaction... batch) {
        return deliver(Removal.GUARDED, batch);
    }

    private Transaction stored(String id) {
        return transactions.forAccount(bookkeeping.id(), 0).items().stream().filter(t -> id.equals(t.reference())).findFirst().orElseThrow();
    }

    private boolean removed(String id) {
        return stored(id).noLongerReported();
    }

    private TransactionFilter privateScope() {
        return new TransactionFilter(null, null, Scope.PRIVATE, null, null, null, null, null);
    }

    // ----- the account

    @Test
    void theAccountIsCreatedOnceAsPrivateCurrentWithoutIbanAndIsInNoList() {
        assertThat(accounts.ensureBookkeepingAccount()).isEqualTo(bookkeeping);

        assertThat(bookkeeping.source()).isEqualTo(Source.BOOKKEEPING);
        assertThat(bookkeeping.scope()).isEqualTo(Scope.PRIVATE);
        assertThat(bookkeeping.kind()).isEqualTo(Kind.CURRENT);
        assertThat(bookkeeping.iban()).isNull();
        assertThat(bookkeeping.archived()).isFalse();
        assertThat(accounts.bookkeepingAccount()).contains(bookkeeping);
        assertThat(accounts.list(false)).extracting(s -> s.account().id()).containsExactly(everyday.id());
        assertThat(accounts.list(true)).isEmpty();
        assertThat(jdbc.sql("select count(*) from account where source = 'bookkeeping'").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void withoutAnAnswerThereIsNoAccount() {
        jdbc.sql("delete from account where source = 'bookkeeping'").update();

        assertThat(accounts.bookkeepingAccount()).isEmpty();
    }

    @Test
    void theNameOfTheAccountCanBeChangedAndNothingElseOfIt() {
        long id = bookkeeping.id();

        Account renamed = accounts.renameBookkeeping(id, "  Company card purchases ");

        assertThat(renamed.name()).isEqualTo("Company card purchases");
        assertThat(renamed.scope()).isEqualTo(bookkeeping.scope());
        assertThat(renamed.kind()).isEqualTo(bookkeeping.kind());
        assertThat(renamed.source()).isEqualTo(Source.BOOKKEEPING);
        assertThat(renamed.archived()).isFalse();
        assertThat(renamed.iban()).isNull();
        assertThat(accounts.bookkeepingAccount().orElseThrow().name()).isEqualTo("Company card purchases");
        assertThat(accounts.ensureBookkeepingAccount().id()).as("the next answer finds the account by its source, not its name").isEqualTo(id);
    }

    @Test
    void aRenameIsRefusedForAnEmptyOrTooLongNameAndForAnyOtherAccountAndStoresNothing() {
        Account other = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);

        assertThatThrownBy(() -> accounts.renameBookkeeping(bookkeeping.id(), "  ")).isInstanceOfSatisfying(AccountException.class,
                e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.NAME_REQUIRED));
        assertThatThrownBy(() -> accounts.renameBookkeeping(bookkeeping.id(), "x".repeat(101))).isInstanceOfSatisfying(AccountException.class,
                e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.NAME_TOO_LONG));
        assertThatThrownBy(() -> accounts.renameBookkeeping(other.id(), "Renamed")).isInstanceOfSatisfying(AccountException.class,
                e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.NOT_BOOKKEEPING));
        assertThatThrownBy(() -> accounts.renameBookkeeping(9999, "Renamed")).isInstanceOfSatisfying(AccountException.class,
                e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.NOT_FOUND));
        assertThat(accounts.get(other.id()).name()).isEqualTo("Everyday");
        assertThat(accounts.bookkeepingAccount().orElseThrow().name()).isEqualTo(AccountService.BOOKKEEPING_ACCOUNT_NAME);
    }

    @Test
    void nothingAboutTheAccountCanBeChangedByHand() {
        long id = bookkeeping.id();
        Money amount = Money.parse("10.00");
        LocalDate day = LocalDate.of(2026, 11, 1);

        assertThatThrownBy(() -> accounts.update(id, "Renamed", Scope.BUSINESS, Kind.CURRENT, null)).isInstanceOfSatisfying(AccountException.class,
                e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.BOOKKEEPING));
        assertThatThrownBy(() -> accounts.archive(id)).isInstanceOf(AccountException.class);
        assertThatThrownBy(() -> accounts.unarchive(id)).isInstanceOf(AccountException.class);
        assertThatThrownBy(() -> accounts.attachToBank(id)).isInstanceOf(AccountException.class);
        assertThatThrownBy(() -> accounts.addBalance(id, amount, day)).isInstanceOfSatisfying(AccountException.class,
                e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.BOOKKEEPING));
        assertThatThrownBy(() -> accounts.correctBalance(id, 1, amount, day)).isInstanceOf(AccountException.class);
        assertThatThrownBy(() -> accounts.removeBalance(id, 1)).isInstanceOf(AccountException.class);
        assertThatThrownBy(() -> accounts.recordImportedBalance(id, amount, day)).isInstanceOf(AccountException.class);
        assertThatThrownBy(() -> accounts.add("Another", Scope.PRIVATE, Kind.CURRENT, null, Source.BOOKKEEPING))
                .isInstanceOfSatisfying(AccountException.class, e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.INVALID_SOURCE));
        assertThat(accounts.get(id)).isEqualTo(bookkeeping);
        assertThat(accounts.history(id)).isEmpty();
    }

    // ----- storing

    @Test
    void anExpenseIsStoredBookedAndNegativeAndARefundPositive() {
        BookkeepingDeliveryReport report = deliver(expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"),
                expense("exp-2", "2026-09-04", -500, "Corner Grocery", "Refund"));

        assertThat(report.applied()).isTrue();
        assertThat(report.delivery().added()).isEqualTo(2);
        Transaction spent = stored("exp-1");
        assertThat(spent.amount().cents()).isEqualTo(-1234);
        assertThat(spent.status()).isEqualTo(TransactionStatus.BOOKED);
        assertThat(spent.source()).isEqualTo(Source.BOOKKEEPING);
        assertThat(spent.accountId()).isEqualTo(bookkeeping.id());
        assertThat(stored("exp-2").amount().cents()).isEqualTo(500);
    }

    @Test
    void theSameAnswerTwiceAddsAndUpdatesNothing() {
        DeliveredTransaction[] answer = {expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"),
                expense("exp-2", "2026-09-04", 500, "Example Gym", "Month")};
        deliver(answer);

        BookkeepingDeliveryReport again = deliver(answer);

        assertThat(again.delivery().added()).isZero();
        assertThat(again.delivery().updated()).isZero();
        assertThat(again.delivery().known()).isEqualTo(2);
        assertThat(again.removed()).isZero();
        assertThat(transactions.storedCount(bookkeeping.id())).isEqualTo(2);
    }

    @Test
    void aChangedExpenseIsUpdatedInPlaceAndKeepsTheNoteTheCategoryAndTheSplit() {
        deliver(expense("exp-1", "2026-09-03", 1000, "Corner Grocery", "Groceries"));
        long id = stored("exp-1").id();
        jdbc.sql("insert into category (id, name, scope, created_at) values (900, 'Food', 'private', '2026-09-01T10:00:00Z')").update();
        jdbc.sql("insert into category (id, name, scope, created_at) values (901, 'Other', 'private', '2026-09-01T10:00:00Z')").update();
        transactions.setNote(id, "for the party");
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, 900, '2026-09-05T10:00:00Z')").param(id).update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -1000, '2026-09-05T10:00:00Z')").param(id).update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (?, 1, -600, 900)").param(id).update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (?, 2, -400, 901)").param(id).update();
        assertThat(transactions.splitMismatches(bookkeeping.id())).isZero();

        BookkeepingDeliveryReport report = deliver(expense("exp-1", "2026-09-06", 1500, "Corner Grocery", "Groceries and more"));

        assertThat(report.delivery().updated()).isEqualTo(1);
        assertThat(report.delivery().added()).isZero();
        Transaction changed = stored("exp-1");
        assertThat(changed.id()).isEqualTo(id);
        assertThat(changed.amount().cents()).isEqualTo(-1500);
        assertThat(changed.bookingDate()).isEqualTo(LocalDate.of(2026, 9, 6));
        assertThat(changed.description()).isEqualTo("Groceries and more");
        assertThat(changed.note()).isEqualTo("for the party");
        assertThat(jdbc.sql("select category_id from transaction_category where transaction_id = ?").param(id).query(Long.class).single()).isEqualTo(900);
        assertThat(jdbc.sql("select count(*), sum(amount_cents) from transaction_split_part where transaction_id = ?").param(id)
                .query((rs, n) -> rs.getLong(1) + "/" + rs.getLong(2)).single()).isEqualTo("2/-1000");
        assertThat(transactions.splitMismatches(bookkeeping.id())).isEqualTo(1);
    }

    @Test
    void anExpenseMissingFromTheNextAnswerIsMarkedRemovedKeptWithItsNoteLeftOutOfTotalsAndRestoredWhenItReturns() {
        deliver(expense("exp-1", "2026-09-03", 1000, "Corner Grocery", "Groceries"), expense("exp-2", "2026-09-04", 2000, "Example Gym", "Month"),
                expense("exp-3", "2026-09-05", 3000, "Corner Grocery", "Groceries"));
        transactions.setNote(stored("exp-2").id(), "kept");
        assertThat(transactions.totals(privateScope()).outgoing().cents()).isEqualTo(-6000);

        BookkeepingDeliveryReport report = deliver(expense("exp-1", "2026-09-03", 1000, "Corner Grocery", "Groceries"),
                expense("exp-3", "2026-09-05", 3000, "Corner Grocery", "Groceries"));

        assertThat(report.applied()).isTrue();
        assertThat(report.removed()).isEqualTo(1);
        assertThat(removed("exp-2")).isTrue();
        assertThat(stored("exp-2").note()).isEqualTo("kept");
        assertThat(transactions.totals(privateScope()).outgoing().cents()).isEqualTo(-4000);
        assertThat(transactions.storedCount(bookkeeping.id())).isEqualTo(3);

        BookkeepingDeliveryReport back = deliver(expense("exp-1", "2026-09-03", 1000, "Corner Grocery", "Groceries"),
                expense("exp-2", "2026-09-04", 2000, "Example Gym", "Month"), expense("exp-3", "2026-09-05", 3000, "Corner Grocery", "Groceries"));

        assertThat(back.restored()).isEqualTo(1);
        assertThat(back.removed()).isZero();
        assertThat(removed("exp-2")).isFalse();
        assertThat(stored("exp-2").note()).isEqualTo("kept");
        assertThat(transactions.totals(privateScope()).outgoing().cents()).isEqualTo(-6000);
    }

    @Test
    void anExpenseDatedBeforeFromAndMissingFromTheAnswerIsNotMarkedRemoved() {
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(expense("old-1", "2026-08-15", 700, "Corner Grocery", "Old"),
                expense("new-1", "2026-09-03", 1000, "Corner Grocery", "New"), expense("new-2", "2026-09-04", 1000, "Corner Grocery", "New")),
                LocalDate.of(2026, 8, 1), Removal.GUARDED);

        BookkeepingDeliveryReport report = deliver(expense("new-1", "2026-09-03", 1000, "Corner Grocery", "New"),
                expense("new-2", "2026-09-04", 1000, "Corner Grocery", "New"));

        assertThat(report.applied()).isTrue();
        assertThat(report.removed()).isZero();
        assertThat(removed("old-1")).isFalse();
    }

    // ----- the guard

    private void storeMany(int count) {
        List<DeliveredTransaction> all = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            all.add(expense("exp-" + i, "2026-09-03", 100 + i, "Corner Grocery", "Groceries"));
        }
        assertThat(transactions.deliverFromBookkeeping(bookkeeping.id(), all, FROM, Removal.GUARDED).applied()).isTrue();
    }

    private BookkeepingDeliveryReport deliverFirst(int count, Removal removal) {
        List<DeliveredTransaction> some = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            some.add(expense("exp-" + i, "2026-09-03", 100 + i, "Corner Grocery", "Groceries"));
        }
        return transactions.deliverFromBookkeeping(bookkeeping.id(), some, FROM, removal);
    }

    private long counted() {
        return jdbc.sql("select count(*) from transactions where account_id = ? and no_longer_reported_at is null").param(bookkeeping.id())
                .query(Long.class).single();
    }

    @Test
    void anEmptyAnswerWhileExpensesAreStoredChangesNothingAndSaysHowManyItWouldRemove() {
        storeMany(3);
        String before = jdbc.sql("select transactions_delivered_at from account where id = ?").param(bookkeeping.id()).query(String.class).single();

        BookkeepingDeliveryReport report = deliverFirst(0, Removal.GUARDED);

        assertThat(report.applied()).isFalse();
        assertThat(report.wouldRemove()).isEqualTo(3);
        assertThat(counted()).isEqualTo(3);
        assertThat(jdbc.sql("select transactions_delivered_at from account where id = ?").param(bookkeeping.id()).query(String.class).single())
                .isEqualTo(before);
    }

    @Test
    void twentyOneRemovalsOutOfThirtyAreHeldBackAndTwentyAreApplied() {
        storeMany(30);

        BookkeepingDeliveryReport held = deliverFirst(9, Removal.GUARDED);

        assertThat(held.applied()).isFalse();
        assertThat(held.wouldRemove()).isEqualTo(21);
        assertThat(counted()).isEqualTo(30);

        BookkeepingDeliveryReport applied = deliverFirst(10, Removal.GUARDED);

        assertThat(applied.applied()).isTrue();
        assertThat(applied.removed()).isEqualTo(20);
        assertThat(counted()).isEqualTo(10);
    }

    @Test
    void confirmingAppliesTheRemovalsWhateverTheirNumberAndALaterSmallAnswerAppliesNormally() {
        storeMany(30);

        BookkeepingDeliveryReport confirmed = deliverFirst(0, Removal.CONFIRMED);

        assertThat(confirmed.applied()).isTrue();
        assertThat(confirmed.removed()).isEqualTo(30);
        assertThat(counted()).isZero();
        assertThat(transactions.storedCount(bookkeeping.id())).isEqualTo(30);

        BookkeepingDeliveryReport back = deliverFirst(30, Removal.GUARDED);

        assertThat(back.restored()).isEqualTo(30);
        assertThat(counted()).isEqualTo(30);
        BookkeepingDeliveryReport small = deliverFirst(29, Removal.GUARDED);
        assertThat(small.applied()).isTrue();
        assertThat(small.removed()).isEqualTo(1);
    }

    @Test
    void anEmptyAnswerWhileNothingIsCountedIsApplied() {
        BookkeepingDeliveryReport report = deliverFirst(0, Removal.GUARDED);

        assertThat(report.applied()).isTrue();
        assertThat(report.removed()).isZero();
    }

    // ----- sums and lists

    @Test
    void aRefundLowersSpendingAndIsNeverIncomeAndARemovedExpenseCountsNowhere() {
        deliver(expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"), expense("exp-2", "2026-09-04", -500, "Corner Grocery", "Refund"),
                expense("exp-3", "2026-09-05", 900, "Example Gym", "Month"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 9, 10), null, 5000, "EUR",
                "Example Client BV", null, "Invoice", TransactionStatus.BOOKED, "inc-1", "raw")));

        TransactionTotals totals = transactions.totals(privateScope());

        assertThat(totals.incoming().cents()).as("only the invoice is income").isEqualTo(5000);
        assertThat(totals.outgoing().cents()).isEqualTo(-1234 + 500 - 900);

        deliver(expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"), expense("exp-2", "2026-09-04", -500, "Corner Grocery", "Refund"));

        assertThat(transactions.totals(privateScope()).outgoing().cents()).isEqualTo(-1234 + 500);
        assertThat(transactions.totals(new TransactionFilter(null, bookkeeping.id(), null, null, null, null, null, null)).incoming().cents()).isZero();
    }

    @Test
    void theExpensesAreSearchableByAccountAndByText() {
        deliver(expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"), expense("exp-2", "2026-09-04", 900, "Example Gym", "Month"));

        assertThat(transactions.search(new TransactionFilter(null, bookkeeping.id(), null, null, null, null, null, null), 0).items()).hasSize(2);
        assertThat(transactions.search(new TransactionFilter("gym", null, null, null, null, null, null, null), 0).items())
                .extracting(Transaction::reference).containsExactly("exp-2");
        assertThat(transactions.search(new TransactionFilter(null, everyday.id(), null, null, null, null, null, null), 0).items()).isEmpty();
    }

    @Test
    void aNewExpenseIsInTheReviewInboxAndARemovedOneIsNot() {
        deliver(expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"), expense("exp-2", "2026-09-04", 900, "Example Gym", "Month"));
        assertThat(transactions.reviewInboxCount()).isEqualTo(2);

        deliver(expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Groceries"));

        assertThat(transactions.reviewInbox(0).items()).extracting(Transaction::reference).containsExactly("exp-1");
        assertThat(transactions.reviewInboxCount()).isEqualTo(1);
    }

    @Test
    void anExpenseIsNoReservationCandidateNoFixedCostChargeAndNoTransfer() {
        deliver(expense("exp-1", "2026-11-15", 10000, "Example Energy", "Energy"));
        fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, LocalDate.of(2026, 1, 15), "Example Energy", null, null);

        assertThat(transactions.bookedSpending(Scope.PRIVATE, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 50)).isEmpty();
        assertThat(fixedCosts.matchPayments()).isZero();
        assertThat(transfers.recognise()).isZero();
        assertThatThrownBy(() -> transfers.markTransfer(stored("exp-1").id())).isInstanceOfSatisfying(TransferException.class,
                e -> assertThat(e.reason()).isEqualTo(TransferException.Reason.BOOKKEEPING));
        assertThatThrownBy(() -> transfers.markNotTransfer(stored("exp-1").id())).isInstanceOf(TransferException.class);
        assertThatThrownBy(() -> transfers.undoChoice(stored("exp-1").id())).isInstanceOf(TransferException.class);

        // The same payment on a private account is all of those things.
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 11, 15), null, -10000, "EUR",
                "Example Energy", null, "Energy", TransactionStatus.BOOKED, "pay-1", "raw")));
        assertThat(transactions.bookedSpending(Scope.PRIVATE, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 50)).hasSize(1);
        assertThat(fixedCosts.matchPayments()).isEqualTo(1);
    }

    @Test
    void aReservationCanAskForPrivateExpensesTooButOnlyBookedSpendingStillReportedAndNotToAnOwnIban() {
        LocalDate from = LocalDate.of(2026, 11, 1);
        LocalDate to = LocalDate.of(2026, 11, 30);
        deliver(expense("exp-1", "2026-11-15", 10000, "Example Energy", "Energy"),
                expense("exp-2", "2026-11-16", 2000, "Example Telecom", "Telecom"),
                new DeliveredTransaction(LocalDate.parse("2026-11-17"), null, 5000, "EUR", "Example Energy", null, "Refund",
                        TransactionStatus.BOOKED, "exp-refund", "{\"id\":\"exp-refund\"}"),
                new DeliveredTransaction(LocalDate.parse("2026-11-18"), null, -3000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "To savings",
                        TransactionStatus.BOOKED, "exp-own", "{\"id\":\"exp-own\"}"));
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        transfers.recognise();
        jdbc.sql("update transactions set no_longer_reported_at = '2026-11-20T00:00:00Z' where id = ?").param(stored("exp-2").id()).update();

        assertThat(transactions.bookedSpending(Scope.PRIVATE, from, to, 50, true)).extracting(Transaction::reference).containsExactly("exp-1");
        assertThat(transactions.bookedSpending(Scope.BUSINESS, from, to, 50, true)).isEmpty();
        assertThat(transactions.bookedSpending(Scope.PRIVATE, from, to, 50)).isEmpty();
        assertThat(transactions.bookedSpending(Scope.PRIVATE, from, to, 50, false)).isEmpty();
        assertThat(transactions.bookedSpending(Scope.PRIVATE, new TransactionFilter(null, null, null, from, to, null, null, null), 0, true)
                .items()).extracting(Transaction::reference).containsExactly("exp-1");
        assertThat(transactions.bookedSpending(Scope.PRIVATE, new TransactionFilter(null, null, null, from, to, null, null, null), 0)
                .items()).isEmpty();
    }
}
