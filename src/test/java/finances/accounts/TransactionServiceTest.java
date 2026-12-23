package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.TransactionException.Reason;
import finances.money.Money;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The transactions store on a real, migrated SQLite file, without the web layer. Fictional data only. */
class TransactionServiceTest {

    private static final String PRIVATE_IBAN = "NL51XMPL0000000001";
    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";
    private static final String SHOP_IBAN = "NL10SHOP0000000101";

    private static final LocalDate DAY = LocalDate.of(2026, 6, 10);

    private final MovableClock clock = new MovableClock(Instant.parse("2026-06-15T10:00:00Z"));
    private AccountService accounts;
    private TransactionService transactions;
    private CleaningService cleaning;
    private JdbcClient jdbc;
    private Account everyday;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
        cleaning = new CleaningService(jdbc, new DataSourceTransactionManager(dataSource));
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
    }

    // ----- helpers

    private static DeliveredTransaction booked(LocalDate date, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, SHOP_IBAN, description,
                TransactionStatus.BOOKED, reference, "raw:" + reference + ":" + description);
    }

    private static DeliveredTransaction pending(LocalDate date, long cents, String counterparty, String description) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, SHOP_IBAN, description,
                TransactionStatus.PENDING, null, "raw:pending:" + description);
    }

    private DeliveryReport deliver(DeliveredTransaction... batch) {
        return transactions.deliver(everyday.id(), Source.CSV, List.of(batch));
    }

    private List<Transaction> stored() {
        return transactions.forAccount(everyday.id(), 0).items();
    }

    private int count() {
        return jdbc.sql("select count(*) from transactions").query(Integer.class).single();
    }

    // ----- which accounts can deliver (issue #703)

    @Test
    void anAccountCanDeliverWhenItIsLinkedToABankOrHoldsAnyTransaction() {
        Account typedOnly = accounts.addManual("Loan", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        Account linked = accounts.addManual("Linked", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        accounts.attachToBank(linked.id());
        Account unlinked = accounts.addManual("Unlinked", Scope.PRIVATE, Kind.CURRENT, "NL94XMPL0000000003");
        accounts.attachToBank(unlinked.id());
        accounts.detachFromBank(unlinked.id());
        Account bookkeeping = accounts.ensureBookkeepingAccount();

        assertThat(transactions.accountsThatDeliver()).containsExactlyInAnyOrder(linked.id(), bookkeeping.id());

        deliver(pending(DAY, -100, "Corner Grocery", "Pending"));
        transactions.deliver(unlinked.id(), Source.CSV, List.of(booked(DAY, -200, "Corner Grocery", "Groceries", "REF-U")));
        jdbc.sql("update transactions set no_longer_reported_at = '2026-06-01T00:00:00Z' where account_id = ?").param(unlinked.id()).update();

        assertThat(transactions.accountsThatDeliver()).as("a pending row and a removed row both count")
                .containsExactlyInAnyOrder(everyday.id(), unlinked.id(), linked.id(), bookkeeping.id()).doesNotContain(typedOnly.id());
    }

    // ----- the same data twice

    @Test
    void theSameBatchTwiceAddsNothing() {
        DeliveredTransaction[] batch = {
                booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"),
                booked(DAY.plusDays(1), -10000, "Example Energy", "Energy bill", "REF-2"),
                booked(DAY.plusDays(2), 123456, "Example Client BV", "Invoice 1", null)
        };

        assertThat(deliver(batch)).isEqualTo(new DeliveryReport(3, 0, 0, 0));
        List<Transaction> first = stored();
        assertThat(deliver(batch)).isEqualTo(new DeliveryReport(0, 0, 3, 0));

        assertThat(count()).isEqualTo(3);
        assertThat(stored()).extracting(Transaction::id).containsExactlyElementsOf(first.stream().map(Transaction::id).toList());
    }

    @Test
    void overlappingBatchesStoreEachTransactionOnce() {
        DeliveredTransaction a = booked(DAY, -100, "Corner Grocery", "Groceries", "REF-1");
        DeliveredTransaction b = booked(DAY.plusDays(1), -200, "Corner Grocery", "Groceries", "REF-2");
        DeliveredTransaction c = booked(DAY.plusDays(2), -300, "Example Telecom", "Phone", null);
        DeliveredTransaction d = booked(DAY.plusDays(3), -400, "Example Gym", "Gym", null);

        assertThat(deliver(a, b, c)).isEqualTo(new DeliveryReport(3, 0, 0, 0));
        assertThat(deliver(b, c, d)).isEqualTo(new DeliveryReport(1, 0, 2, 0));

        assertThat(count()).isEqualTo(4);
    }

    @Test
    void twoIdenticalTransactionsInOneBatchAreBothKeptAndNeverMultiplied() {
        DeliveredTransaction coffee = booked(DAY, -250, "Corner Grocery", "Coffee", null);

        assertThat(deliver(coffee, coffee)).isEqualTo(new DeliveryReport(2, 0, 0, 0));
        assertThat(deliver(coffee, coffee)).isEqualTo(new DeliveryReport(0, 0, 2, 0));
        assertThat(count()).isEqualTo(2);
        // A bigger batch of the same fingerprint adds only the ones beyond what was there.
        assertThat(deliver(coffee, coffee, coffee)).isEqualTo(new DeliveryReport(1, 0, 2, 0));
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void theSameTextTypedADifferentWayIsTheSameTransactionWithoutAReference() {
        deliver(booked(DAY, -250, "Corner Grocery", "Weekly   groceries", null));

        DeliveryReport again = deliver(booked(DAY, -250, "  corner grocery ", "weekly groceries", null));

        assertThat(again.added()).isZero();
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void sameDataOnAnotherAccountIsAnotherTransaction() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        DeliveredTransaction t = booked(DAY, -250, "Corner Grocery", "Coffee", "REF-1");

        deliver(t);
        DeliveryReport other = transactions.deliver(savings.id(), Source.CSV, List.of(t));

        assertThat(other.added()).isEqualTo(1);
        assertThat(count()).isEqualTo(2);
    }

    // ----- pending then booked

    @Test
    void aPendingTransactionThatArrivesAsBookedWithAReferenceIsTheSameTransaction() {
        deliver(pending(DAY, -4500, "Example Insurance", "Premium"));
        long id = stored().getFirst().id();

        DeliveryReport report = deliver(booked(DAY, -4500, "Example Insurance", "Premium", "REF-9"));

        assertThat(report).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo(id);
            assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED);
            assertThat(t.reference()).isEqualTo("REF-9");
        });
        assertThat(deliver(booked(DAY, -4500, "Example Insurance", "Premium", "REF-9"))).isEqualTo(new DeliveryReport(0, 0, 1, 0));
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void aPendingTransactionThatArrivesAsBookedWithoutAReferenceIsTheSameTransaction() {
        deliver(pending(DAY, -4500, "Example Insurance", "Premium"));

        DeliveryReport report = deliver(booked(DAY, -4500, "Example Insurance", "Premium", null));

        assertThat(report).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(stored()).singleElement().satisfies(t -> assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED));
    }

    @Test
    void twoPendingOnesBecomeTwoBookedOnesNotFour() {
        deliver(pending(DAY, -250, "Corner Grocery", "Coffee"), pending(DAY, -250, "Corner Grocery", "Coffee"));

        deliver(booked(DAY, -250, "Corner Grocery", "Coffee", "REF-1"), booked(DAY, -250, "Corner Grocery", "Coffee", "REF-2"));

        assertThat(count()).isEqualTo(2);
        assertThat(stored()).extracting(Transaction::status).containsOnly(TransactionStatus.BOOKED);
    }

    @Test
    void aPendingOneLeftOverAfterASiblingWasBookedStaysTheSameRowInEitherOrder() {
        for (boolean pendingFirst : new boolean[] {true, false}) {
            Account account = accounts.addManual("Order " + pendingFirst, Scope.PRIVATE, Kind.CURRENT, null);
            DeliveredTransaction p = pending(DAY, -250, "Corner Grocery", "Coffee");
            DeliveredTransaction b = booked(DAY, -250, "Corner Grocery", "Coffee", "REF-2");
            transactions.deliver(account.id(), Source.BANK, List.of(p, p));

            transactions.deliver(account.id(), Source.BANK, pendingFirst ? List.of(p, b) : List.of(b, p));
            transactions.deliver(account.id(), Source.BANK, pendingFirst ? List.of(p, b) : List.of(b, p));

            List<Transaction> rows = transactions.forAccount(account.id(), 0).items();
            assertThat(rows).hasSize(2);
            assertThat(rows).extracting(Transaction::status).containsExactlyInAnyOrder(TransactionStatus.BOOKED, TransactionStatus.PENDING);
        }
    }

    @Test
    void aPendingTransactionWithItsOwnReferenceBecomesTheBookedOneWithAnotherReference() {
        deliver(new DeliveredTransaction(DAY, null, -4500, "EUR", "Example Insurance", null, "Premium",
                TransactionStatus.PENDING, "PEND-1", "raw"));

        DeliveryReport report = deliver(booked(DAY, -4500, "Example Insurance", "Premium", "BOOK-1"));

        assertThat(report).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED);
            assertThat(t.reference()).isEqualTo("BOOK-1");
        });
    }

    @Test
    void aBookedTransactionNeverGoesBackToPending() {
        deliver(booked(DAY, -4500, "Example Insurance", "Premium", null));

        DeliveryReport late = deliver(pending(DAY, -4500, "Example Insurance", "Premium"));

        assertThat(late.added()).isZero();
        assertThat(stored()).singleElement().satisfies(t -> assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED));
    }

    // ----- updates change only what the source owns

    @Test
    void anUpdateChangesTheSourceFieldsAndKeepsFirstSeen() {
        deliver(booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"));
        Transaction before = stored().getFirst();
        clock.set(Instant.parse("2026-06-16T08:00:00Z"));

        DeliveryReport report = deliver(booked(DAY, -1299, "Corner Grocery", "Groceries and bags", "REF-1"));

        assertThat(report).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        Transaction after = stored().getFirst();
        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.amount()).isEqualTo(Money.eur(-1299));
        assertThat(after.description()).isEqualTo("Groceries and bags");
        assertThat(after.firstSeenAt()).isEqualTo(Instant.parse("2026-06-15T10:00:00Z"));
        assertThat(after.lastSeenAt()).isEqualTo(Instant.parse("2026-06-16T08:00:00Z"));
        assertThat(transactions.raw(after.id())).isEqualTo("raw:REF-1:Groceries and bags");
    }

    @Test
    void theOwnersNoteSurvivesEveryRedeliveryAndUpdate() {
        deliver(booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"), booked(DAY, -999, "Example Gym", "Gym", null));
        List<Transaction> rows = stored();
        rows.forEach(t -> transactions.setNote(t.id(), "Paid for Robin Example"));

        deliver(booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"), booked(DAY, -999, "Example Gym", "Gym", null));
        deliver(booked(DAY, -1500, "Corner Grocery", "Groceries, corrected", "REF-1"));
        deliver(pending(DAY, -999, "Example Gym", "Gym"));

        assertThat(stored()).hasSize(2).extracting(Transaction::note).containsOnly("Paid for Robin Example");
        assertThat(count()).isEqualTo(2);
        assertThat(stored()).extracting(Transaction::description).contains("Groceries, corrected");
    }

    @Test
    void aNoteIsSetChangedAndRemovedByTheOwnerOnly() {
        deliver(booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"));
        long id = stored().getFirst().id();

        transactions.setNote(id, "  first  ");
        assertThat(transactions.get(id).note()).isEqualTo("first");
        transactions.setNote(id, "second");
        assertThat(transactions.get(id).note()).isEqualTo("second");
        transactions.setNote(id, "   ");
        assertThat(transactions.get(id).note()).isNull();

        assertThatThrownBy(() -> transactions.setNote(id, "x".repeat(TransactionService.MAX_NOTE_LENGTH + 1)))
                .isInstanceOfSatisfying(TransactionException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NOTE_TOO_LONG));
        assertThatThrownBy(() -> transactions.setNote(9999, "note"))
                .isInstanceOfSatisfying(TransactionException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
    }

    // ----- edges

    @Test
    void aFailingBatchLeavesNothingBehind() {
        deliver(booked(DAY, -100, "Corner Grocery", "Before", "REF-0"));
        Instant deliveredBefore = transactions.lastDelivered(everyday.id()).orElseThrow();
        clock.set(Instant.parse("2026-06-20T10:00:00Z"));

        Stream<DeliveredTransaction> failing = Stream.concat(
                Stream.of(booked(DAY, -200, "Corner Grocery", "One", "REF-1"),
                        booked(DAY, -300, "Corner Grocery", "Two", "REF-2"),
                        booked(DAY, -100, "Corner Grocery", "Before, changed", "REF-0")),
                Stream.generate(() -> {
                    throw new IllegalStateException("the file broke halfway");
                }));

        assertThatThrownBy(() -> transactions.deliver(everyday.id(), Source.CSV, failing)).isInstanceOf(IllegalStateException.class);

        assertThat(count()).isEqualTo(1);
        assertThat(stored().getFirst().description()).isEqualTo("Before");
        assertThat(transactions.lastDelivered(everyday.id())).contains(deliveredBefore);
    }

    @Test
    void aBatchForAnArchivedAccountIsRefusedAndStoresNothing() {
        accounts.archive(everyday.id());

        assertThatThrownBy(() -> deliver(booked(DAY, -100, "Corner Grocery", "Groceries", "REF-1")))
                .isInstanceOfSatisfying(TransactionException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ARCHIVED));

        assertThat(count()).isZero();
        accounts.unarchive(everyday.id());
        assertThat(deliver(booked(DAY, -100, "Corner Grocery", "Groceries", "REF-1")).added()).isEqualTo(1);
    }

    @Test
    void aBatchForAnUnknownAccountIsRefused() {
        assertThatThrownBy(() -> transactions.deliver(9999, Source.CSV, List.of()))
                .isInstanceOfSatisfying(TransactionException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
    }

    @Test
    void aTransactionInAnotherCurrencyIsRefusedAndCountedAndTheRestIsStored() {
        DeliveredTransaction dollars = new DeliveredTransaction(DAY, null, -500, "USD", "Corner Grocery", null, "Souvenir",
                TransactionStatus.BOOKED, "REF-USD", "raw");
        DeliveredTransaction unknown = new DeliveredTransaction(DAY, null, -500, "XXX", "Corner Grocery", null, "Unknown",
                TransactionStatus.BOOKED, "REF-XXX", "raw");

        DeliveryReport report = deliver(booked(DAY, -100, "Corner Grocery", "Groceries", "REF-1"), dollars, unknown);

        assertThat(report).isEqualTo(new DeliveryReport(1, 0, 0, 2));
        assertThat(report.total()).isEqualTo(3);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void aTransactionWithoutABookingDateOrStatusCannotBeBuilt() {
        assertThatThrownBy(() -> new DeliveredTransaction(null, null, -1, "EUR", null, null, "", TransactionStatus.BOOKED, null, ""))
                .isInstanceOfSatisfying(TransactionException.class, e -> assertThat(e.reason()).isEqualTo(Reason.INCOMPLETE));
        assertThatThrownBy(() -> new DeliveredTransaction(DAY, null, -1, "EUR", null, null, "", null, null, ""))
                .isInstanceOfSatisfying(TransactionException.class, e -> assertThat(e.reason()).isEqualTo(Reason.INCOMPLETE));
    }

    @Test
    void optionalFieldsMayBeMissing() {
        deliver(new DeliveredTransaction(DAY, DAY.plusDays(1), 5000, "EUR", null, null, null, TransactionStatus.BOOKED, "  ", null));

        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.counterpartyName()).isNull();
            assertThat(t.counterpartyIban()).isNull();
            assertThat(t.description()).isEmpty();
            assertThat(t.reference()).isNull();
            assertThat(t.valueDate()).isEqualTo(DAY.plusDays(1));
            assertThat(t.amount()).isEqualTo(Money.eur(5000));
        });
    }

    @Test
    void aLargeBatchIsReadOneAtATimeAndStoredOnce() {
        int size = 20_000;
        // Generated lazily: nothing here holds the whole batch.
        Stream<DeliveredTransaction> large = IntStream.range(0, size)
                .mapToObj(i -> i % 2 == 0
                        ? booked(DAY.minusDays(i % 300), -(i + 1), "Corner Grocery", "Item " + i, "REF-" + i)
                        : booked(DAY.minusDays(i % 300), -(i + 1), "Example Energy", "Item " + i, null));

        assertThat(transactions.deliver(everyday.id(), Source.CSV, large)).isEqualTo(new DeliveryReport(size, 0, 0, 0));
        Stream<DeliveredTransaction> again = IntStream.range(0, size)
                .mapToObj(i -> i % 2 == 0
                        ? booked(DAY.minusDays(i % 300), -(i + 1), "Corner Grocery", "Item " + i, "REF-" + i)
                        : booked(DAY.minusDays(i % 300), -(i + 1), "Example Energy", "Item " + i, null));
        assertThat(transactions.deliver(everyday.id(), Source.CSV, again)).isEqualTo(new DeliveryReport(0, 0, size, 0));

        assertThat(count()).isEqualTo(size);
    }

    // ----- when it was delivered

    @Test
    void anAccountShowsWhenItsTransactionsWereLastDeliveredEvenWhenNothingNewCame() {
        Account other = accounts.addManual("Other", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        assertThat(transactions.lastDelivered(everyday.id())).isEmpty();
        assertThat(transactions.lastDelivered()).isEmpty();

        deliver(booked(DAY, -100, "Corner Grocery", "Groceries", "REF-1"));
        assertThat(transactions.lastDelivered(everyday.id())).contains(Instant.parse("2026-06-15T10:00:00Z"));

        clock.set(Instant.parse("2026-06-18T07:30:00Z"));
        deliver(booked(DAY, -100, "Corner Grocery", "Groceries", "REF-1"));
        assertThat(transactions.lastDelivered(everyday.id())).contains(Instant.parse("2026-06-18T07:30:00Z"));

        assertThat(transactions.lastDelivered(other.id())).isEmpty();
        assertThat(transactions.lastDelivered()).containsOnlyKeys(everyday.id());
    }

    // ----- listing

    @Test
    void listingIsNewestFirstPagedAndAcrossAccountsShowsTheAccountName() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i < TransactionService.PAGE_SIZE + 5; i++) {
            many.add(booked(DAY.minusDays(i), -(i + 1), "Corner Grocery", "Item " + i, "REF-" + i));
        }
        transactions.deliver(everyday.id(), Source.CSV, many);
        transactions.deliver(savings.id(), Source.CSV, List.of(booked(DAY.plusDays(30), 5000, "Example Client BV", "Interest", "REF-S")));

        TransactionPage first = transactions.forAccount(everyday.id(), 0);
        assertThat(first.items()).hasSize(TransactionService.PAGE_SIZE);
        assertThat(first.hasNext()).isTrue();
        assertThat(first.hasPrevious()).isFalse();
        assertThat(first.items().getFirst().bookingDate()).isEqualTo(DAY);
        TransactionPage second = transactions.forAccount(everyday.id(), 1);
        assertThat(second.items()).hasSize(5);
        assertThat(second.hasNext()).isFalse();
        assertThat(second.hasPrevious()).isTrue();
        assertThat(second.items().getFirst().bookingDate()).isEqualTo(DAY.minusDays(TransactionService.PAGE_SIZE));
        assertThat(transactions.forAccount(everyday.id(), -3).page()).isZero();

        TransactionPage all = transactions.all(0);
        assertThat(all.items().getFirst().accountName()).isEqualTo("Savings");
        assertThat(all.items().getFirst().bookingDate()).isEqualTo(DAY.plusDays(30));
        assertThat(all.items().get(1).accountName()).isEqualTo("Everyday");
    }

    // ----- hard rule 11

    @Test
    void noAmountIbanOrCounterpartyIsWrittenToTheLogDuringABatch() {
        LogCapture log = LogCapture.open();
        try (log) {
            DeliveredTransaction pendingOne = pending(DAY, -123456, "Example Landlord", "Rent for June");
            transactions.deliver(everyday.id(), Source.BANK, List.of(
                    pendingOne,
                    booked(DAY, -123456, "Example Landlord", "Rent for June", "REF-RENT"),
                    booked(DAY, -999, "Example Gym", "Gym", null),
                    new DeliveredTransaction(DAY, null, -777, "USD", "Corner Grocery", SHOP_IBAN, "Souvenir", TransactionStatus.BOOKED, "REF-USD", "raw")));
            transactions.deliver(everyday.id(), Source.BANK, List.of(booked(DAY, -999, "Example Gym", "Gym", null)));
            // A changed field the category rules read sets rows back, which the application logs as a count (finances.* INFO).
            jdbc.sql("update transactions set rules_checked = 1").update();
            transactions.deliver(everyday.id(), Source.BANK, List.of(booked(DAY, -123456, "Example Landlord", "Rent for July", "REF-RENT")));
            assertThatThrownBy(() -> transactions.deliver(9999, Source.BANK, List.of(booked(DAY, -999, "Example Gym", "Gym", null))))
                    .isInstanceOf(TransactionException.class);
            // The clean layer (issue #81): a card payment is derived on delivery, and the background pass derives an older row.
            transactions.deliver(everyday.id(), Source.BANK, List.of(
                    new DeliveredTransaction(DAY, null, -4321, "EUR", null, null,
                            "BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234",
                            TransactionStatus.BOOKED, "REF-CARD", "raw")));
            jdbc.sql("update transactions set clean_version = null").update();
            cleaning.rederive();
            accounts.archive(everyday.id());
            assertThatThrownBy(() -> deliver(booked(DAY, -555, "Example Gym", "Gym", null))).isInstanceOf(TransactionException.class);
        }

        // The messages, and what is attached to them (a refusal is logged by the transaction manager as it
        // rolls back): the exception text names the reason only.
        String everything = String.join("\n", log.list.stream()
                .map(event -> event.getFormattedMessage() + (event.getThrowableProxy() == null ? "" : " " + event.getThrowableProxy().getMessage()))
                .toList());
        assertThat(everything).doesNotContain("Landlord", "Gym", "Grocery", SHOP_IBAN, PRIVATE_IBAN, "1234", "999", "777", "Rent", "REF-");
        assertThat(log.list).as("the log was captured").isNotEmpty();
    }

    // ----- the clean layer next to what the source delivered (issue #81)

    private static final String CARD_TEXT = "BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234";

    private Transaction onlyRow() {
        return stored().getFirst();
    }

    @Test
    void aDeliveryStoresTheCleanFieldsAtTheCurrentVersionAndKeepsTheDeliveredOnes() {
        deliver(new DeliveredTransaction(DAY, null, -1234, "EUR", null, null, CARD_TEXT, TransactionStatus.BOOKED, "REF-CARD", "raw card"));

        Transaction t = onlyRow();
        assertThat(t.cleanCounterparty()).isEqualTo("Corner Grocery");
        assertThat(t.cleanDescription()).isEmpty();
        assertThat(t.counterpartyName()).isNull();
        assertThat(t.description()).isEqualTo(CARD_TEXT);
        assertThat(t.shownCounterparty()).isEqualTo("Corner Grocery");
        assertThat(jdbc.sql("select clean_pattern || clean_version from transactions").query(String.class).single())
                .isEqualTo("card" + CleanText.VERSION);
        assertThat(transactions.raw(t.id())).isEqualTo("raw card");
    }

    @Test
    void deliveringTheSameBatchAgainKeepsIdentityAndStoresNothingTwice() {
        DeliveredTransaction card = new DeliveredTransaction(DAY, null, -1234, "EUR", null, null, CARD_TEXT, TransactionStatus.BOOKED, null, "raw card");
        deliver(card);
        var before = jdbc.sql("select id, fingerprint, reference, occurrence, clean_counterparty, clean_version from transactions").query().listOfRows();

        assertThat(deliver(card)).isEqualTo(new DeliveryReport(0, 0, 1, 0));

        assertThat(jdbc.sql("select id, fingerprint, reference, occurrence, clean_counterparty, clean_version from transactions").query().listOfRows())
                .isEqualTo(before);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void aRowWithoutCleanFieldsShowsTheDeliveredOnesUntilItIsDerived() {
        deliver(new DeliveredTransaction(DAY, null, -1234, "EUR", "Example Gym via Example Pay", null, "Membership", TransactionStatus.BOOKED, "R", "raw"));
        jdbc.sql("update transactions set clean_counterparty = null, clean_counterparty_iban = null, clean_description = null, "
                + "clean_pattern = null, clean_version = null").update();

        assertThat(onlyRow().shownCounterparty()).isEqualTo("Example Gym via Example Pay");
        assertThat(onlyRow().shownDescription()).isEqualTo("Membership");

        assertThat(cleaning.rederive()).isEqualTo(1);
        assertThat(onlyRow().shownCounterparty()).isEqualTo("Example Gym");
    }

    @Test
    void aPendingRowTakenOverByTheBookedOneKeepsItsIdAndNoteAndRefreshesTheCleanFields() {
        deliverBank(pendingWithReference(DAY, -800, "Example Gym via Example Pay", "Day pass", "R1"));
        long id = onlyRow().id();
        transactions.setNote(id, "With Alex Sample");
        jdbc.sql("update transactions set clean_counterparty = 'stale', clean_version = 0 where id = ?").param(id).update();

        deliverBank(booked(DAY, -800, "Example Gym via Example Pay", "Day pass", "B1"));

        assertThat(stored()).hasSize(1);
        Transaction t = onlyRow();
        assertThat(t.id()).isEqualTo(id);
        assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED);
        assertThat(t.note()).isEqualTo("With Alex Sample");
        assertThat(t.cleanCounterparty()).isEqualTo("Example Gym");
        assertThat(jdbc.sql("select clean_version from transactions").query(Integer.class).single()).isEqualTo(CleanText.VERSION);
    }

    @Test
    void aDeliveryNeverWritesTheNoteOfTheOwner() {
        deliver(booked(DAY, -1234, "Example Gym via Example Pay", "Gym", "REF-1"));
        transactions.setNote(onlyRow().id(), "mine");

        deliver(booked(DAY, -1234, "Example Gym", "Gym", "REF-1"));

        assertThat(onlyRow().note()).isEqualTo("mine");
        assertThat(onlyRow().cleanCounterparty()).isEqualTo("Example Gym");
    }

    // ----- a pending transaction that is booked under a new reference (issue #10)

    private static DeliveredTransaction pendingWithReference(LocalDate date, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, SHOP_IBAN, description,
                TransactionStatus.PENDING, reference, "raw:pending:" + reference);
    }

    private DeliveryReport deliverBank(DeliveredTransaction... batch) {
        return transactions.deliver(everyday.id(), Source.BANK, List.of(batch));
    }

    @Test
    void aPendingRowDeliveredAgainInTheSameBatchIsNotTakenOverByAnIdenticalSecondPurchase() {
        // The store has pending R1; the batch is [pending R1, booked B9], B9 being an identical second purchase.
        deliverBank(pendingWithReference(DAY, -800, "Example Gym", "Day pass", "R1"));

        DeliveryReport report = deliverBank(
                pendingWithReference(DAY, -800, "Example Gym", "Day pass", "R1"),
                booked(DAY, -800, "Example Gym", "Day pass", "B9"));

        assertThat(report).isEqualTo(new DeliveryReport(1, 0, 1, 0));
        assertThat(stored()).hasSize(2).extracting(Transaction::reference).containsExactlyInAnyOrder("R1", "B9");
    }

    @Test
    void theSameTwoPurchasesInTheOtherOrderOfTheBatchAlsoStayTwoRows() {
        deliverBank(pendingWithReference(DAY, -800, "Example Gym", "Day pass", "R1"));

        deliverBank(
                booked(DAY, -800, "Example Gym", "Day pass", "B9"),
                pendingWithReference(DAY, -800, "Example Gym", "Day pass", "R1"));

        assertThat(stored()).hasSize(2);
        assertThat(stored()).extracting(Transaction::status).containsExactlyInAnyOrder(TransactionStatus.BOOKED, TransactionStatus.PENDING);
    }

    @Test
    void aBookedPurchaseListedBeforeAPendingOneDoesNotTakeOverThePendingRowOrItsNote() {
        deliverBank(pendingWithReference(DAY, -800, "Example Gym", "Day pass", "R1"));
        long pendingId = stored().getFirst().id();
        transactions.setNote(pendingId, "With Alex Sample");

        // Booked first, then the still pending one: same amount and text.
        DeliveryReport report = deliverBank(
                booked(DAY, -800, "Example Gym", "Day pass", "B9"),
                pendingWithReference(DAY, -800, "Example Gym", "Day pass", "R1"));

        assertThat(report).isEqualTo(new DeliveryReport(1, 0, 1, 0));
        assertThat(stored()).hasSize(2);
        assertThat(stored()).filteredOn(t -> t.id() == pendingId).singleElement().satisfies(t -> {
            assertThat(t.status()).isEqualTo(TransactionStatus.PENDING);
            assertThat(t.reference()).isEqualTo("R1");
            assertThat(t.note()).isEqualTo("With Alex Sample");
        });
        assertThat(stored()).filteredOn(t -> t.id() != pendingId).singleElement().satisfies(t -> {
            assertThat(t.reference()).isEqualTo("B9");
            assertThat(t.note()).isNull();
        });
    }

    @Test
    void aPendingRowIsBookedUnderAnotherDateAndKeepsItsIdentityAndNote() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"));
        long id = stored().getFirst().id();
        transactions.setNote(id, "With Alex Sample");

        DeliveryReport report = deliverBank(booked(DAY.plusDays(2), -800, "Example Gym", "Day pass", "B9"));

        assertThat(report).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo(id);
            assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED);
            assertThat(t.bookingDate()).isEqualTo(DAY.plusDays(2));
            assertThat(t.note()).isEqualTo("With Alex Sample");
        });
        // Delivering the booked one again changes nothing.
        assertThat(deliverBank(booked(DAY.plusDays(2), -800, "Example Gym", "Day pass", "B9"))).isEqualTo(new DeliveryReport(0, 0, 1, 0));
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void theTakeoverReachesBackExactlyTheNamedNumberOfDays() {
        assertThat(TransactionService.PENDING_TAKEOVER_DAYS).isEqualTo(7);
        LocalDate booking = DAY.plusDays(TransactionService.PENDING_TAKEOVER_DAYS);

        // Dated exactly the limit earlier: the same purchase.
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"));
        assertThat(deliverBank(booked(booking, -800, "Example Gym", "Day pass", "B1"))).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(count()).isEqualTo(1);

        // One day further back than the limit: another purchase.
        deliverBank(pending(DAY.minusDays(1), -900, "Example Gym", "Day pass"));
        assertThat(deliverBank(booked(booking, -900, "Example Gym", "Day pass", "B2"))).isEqualTo(new DeliveryReport(1, 0, 0, 0));
        assertThat(count()).isEqualTo(3);
    }

    private static DeliveredTransaction pendingDatedByFetch(LocalDate fetchDay, long cents, String counterparty, String description) {
        return new DeliveredTransaction(fetchDay, null, cents, "EUR", counterparty, SHOP_IBAN, description,
                TransactionStatus.PENDING, null, "raw:pending:" + description, true);
    }

    @Test
    void aPendingRowDatedByTheFetchDayIsAlsoTakenOverByABookedDateUpToTheNamedNumberOfDaysEarlier() {
        int days = TransactionService.PENDING_TAKEOVER_DAYS;

        // Booked exactly the limit before the day it was first seen: the same purchase.
        deliverBank(pendingDatedByFetch(DAY, -800, "Example Gym", "Day pass"));
        long id = stored().getFirst().id();
        assertThat(deliverBank(booked(DAY.minusDays(days), -800, "Example Gym", "Day pass", "B1"))).isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo(id);
            assertThat(t.bookingDate()).isEqualTo(DAY.minusDays(days));
        });

        // One day further back than the limit: another purchase.
        deliverBank(pendingDatedByFetch(DAY, -900, "Example Gym", "Day pass"));
        assertThat(deliverBank(booked(DAY.minusDays(days + 1), -900, "Example Gym", "Day pass", "B2"))).isEqualTo(new DeliveryReport(1, 0, 0, 0));
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void aPendingRowDatedByTheFetchDayStillTakesTheLaterDatesTheOldRuleTook() {
        deliverBank(pendingDatedByFetch(DAY, -800, "Example Gym", "Day pass"));

        assertThat(deliverBank(booked(DAY.plusDays(TransactionService.PENDING_TAKEOVER_DAYS), -800, "Example Gym", "Day pass", "B1")))
                .isEqualTo(new DeliveryReport(0, 1, 0, 0));
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void theWiderWindowNeedsTheSameAmountCounterpartyAndDescriptionAndNeverAppliesToADatedPendingRow() {
        deliverBank(pendingDatedByFetch(DAY, -800, "Example Gym", "Day pass"), pending(DAY, -900, "Example Gym", "Day pass"));

        assertThat(deliverBank(booked(DAY.minusDays(2), -801, "Example Gym", "Day pass", "B1")).added()).isEqualTo(1);
        assertThat(deliverBank(booked(DAY.minusDays(2), -800, "Example Telecom", "Day pass", "B2")).added()).isEqualTo(1);
        assertThat(deliverBank(booked(DAY.minusDays(2), -800, "Example Gym", "Month pass", "B3")).added()).isEqualTo(1);
        // The bank dated this pending row itself: a booked date before it is another purchase, as before.
        assertThat(deliverBank(booked(DAY.minusDays(2), -900, "Example Gym", "Day pass", "B4")).added()).isEqualTo(1);

        assertThat(stored()).filteredOn(Transaction::pending).hasSize(2);
    }

    @Test
    void aLaterDeliveryWithADateFromTheBankClearsTheMarkAndTheWiderWindowGoesWithIt() {
        DeliveredTransaction undated = new DeliveredTransaction(DAY, null, -800, "EUR", "Example Gym", SHOP_IBAN, "Day pass",
                TransactionStatus.PENDING, "R1", "raw:undated", true);
        DeliveredTransaction dated = new DeliveredTransaction(DAY, null, -800, "EUR", "Example Gym", SHOP_IBAN, "Day pass",
                TransactionStatus.PENDING, "R1", "raw:dated", false);
        deliverBank(undated);
        assertThat(jdbc.sql("select dated_by_fetch from transactions").query(Integer.class).single()).isOne();

        deliverBank(dated);

        assertThat(jdbc.sql("select dated_by_fetch from transactions").query(Integer.class).single()).isZero();
        assertThat(deliverBank(booked(DAY.minusDays(2), -800, "Example Gym", "Day pass", "B1")).added()).isEqualTo(1);
        assertThat(count()).isEqualTo(2);
    }

    @Test
    void aBookedRowIsNeverMarkedAsDatedByTheFetch() {
        deliverBank(new DeliveredTransaction(DAY, null, -800, "EUR", "Example Gym", SHOP_IBAN, "Day pass", TransactionStatus.BOOKED, "B1", "raw", true));

        assertThat(jdbc.sql("select dated_by_fetch from transactions").query(Integer.class).single()).isZero();
    }

    @Test
    void aPendingRowDatedAfterTheBookingDateIsAnotherPurchase() {
        deliverBank(pending(DAY.plusDays(1), -800, "Example Gym", "Day pass"));

        assertThat(deliverBank(booked(DAY, -800, "Example Gym", "Day pass", "B1"))).isEqualTo(new DeliveryReport(1, 0, 0, 0));
        assertThat(count()).isEqualTo(2);
    }

    @Test
    void aBookedTransactionTakesOverOnlyAPendingRowWithTheSameAmountCounterpartyAndDescription() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"));

        assertThat(deliverBank(booked(DAY, -801, "Example Gym", "Day pass", "B1")).added()).isEqualTo(1);
        assertThat(deliverBank(booked(DAY, -800, "Example Telecom", "Day pass", "B2")).added()).isEqualTo(1);
        assertThat(deliverBank(booked(DAY, -800, "Example Gym", "Month pass", "B3")).added()).isEqualTo(1);

        assertThat(stored()).filteredOn(Transaction::pending).hasSize(1);
        assertThat(count()).isEqualTo(4);
    }

    @Test
    void theOldestPendingRowIsTakenOverFirst() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"), pending(DAY.plusDays(1), -800, "Example Gym", "Day pass"));

        deliverBank(booked(DAY.plusDays(3), -800, "Example Gym", "Day pass", "B1"));

        assertThat(stored()).filteredOn(Transaction::pending).singleElement()
                .satisfies(t -> assertThat(t.bookingDate()).isEqualTo(DAY.plusDays(1)));
    }

    @Test
    void aPendingItemWithoutAnyDateKeepsTheDayItWasFirstSeen() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"), pending(DAY.plusDays(2), -800, "Example Gym", "Other pass"));

        assertThat(transactions.pendingBankDate(everyday.id(), -800, " example  GYM ", "day pass")).contains(DAY);
        assertThat(transactions.pendingBankDate(everyday.id(), -800, "Example Gym", "Other pass")).contains(DAY.plusDays(2));
        assertThat(transactions.pendingBankDate(everyday.id(), -801, "Example Gym", "Day pass")).isEmpty();
        assertThat(transactions.pendingBankDate(everyday.id(), -800, "Example Gym", "Month pass")).isEmpty();
    }

    // ----- a pending row with a split of the owner (issue #99)

    private void splitInTwo(long id, long cents) {
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, ?, '2026-06-15T10:00:00Z')").params(id, cents).update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (?, 1, ?, 1)")
                .params(id, cents / 2).update();
        jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (?, 2, ?, 5)")
                .params(id, cents - cents / 2).update();
    }

    @Test
    void aPendingRowWithASplitIsKeptAndMarkedWhenTheBankNoLongerReportsItAndItsPartsStay() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"), pending(DAY, -900, "Example Gym", "Other pass"));
        long split = stored().stream().filter(t -> t.shownDescription().equals("Day pass")).findFirst().orElseThrow().id();
        splitInTwo(split, -800);

        BankDeliveryReport report = transactions.deliverFromBank(everyday.id(), List.of(), null);

        assertThat(report.pendingRemoved()).isEqualTo(1);
        assertThat(report.pendingKept()).isEqualTo(1);
        assertThat(transactions.get(split).noLongerReported()).isTrue();
        assertThat(jdbc.sql("select count(*) from transaction_split_part where transaction_id = ?").param(split).query(Long.class).single()).isEqualTo(2);
    }

    // ----- pending rows the bank no longer reports (issue #10)

    private BankDeliveryReport fromBank(LocalDate coveredFrom, DeliveredTransaction... batch) {
        return transactions.deliverFromBank(everyday.id(), List.of(batch), coveredFrom);
    }

    @Test
    void aPendingRowTheBankNoLongerReportsIsRemovedWhenItHasNoNote() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"), booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"));

        BankDeliveryReport report = fromBank(DAY.minusDays(5), booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"));

        assertThat(report.pendingRemoved()).isEqualTo(1);
        assertThat(report.pendingKept()).isZero();
        assertThat(report.delivered()).isEqualTo(new DeliveryReport(0, 0, 1, 0));
        assertThat(stored()).singleElement().satisfies(t -> assertThat(t.reference()).isEqualTo("REF-1"));
    }

    @Test
    void aPendingRowWithANoteIsKeptAndMarkedAndTheMarkGoesWhenTheBankReportsItAgain() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"));
        transactions.setNote(stored().getFirst().id(), "With Alex Sample");

        BankDeliveryReport report = fromBank(DAY.minusDays(5));

        assertThat(report.pendingRemoved()).isZero();
        assertThat(report.pendingKept()).isEqualTo(1);
        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.noLongerReported()).isTrue();
            assertThat(t.note()).isEqualTo("With Alex Sample");
        });

        fromBank(DAY.minusDays(5), pending(DAY, -800, "Example Gym", "Day pass"));

        assertThat(stored()).singleElement().satisfies(t -> assertThat(t.noLongerReported()).isFalse());
    }

    @Test
    void aPendingRowThatBecameBookedInThisFetchIsNotCountedAsNoLongerReported() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"));
        transactions.setNote(stored().getFirst().id(), "With Alex Sample");

        BankDeliveryReport report = fromBank(DAY.minusDays(5), booked(DAY.plusDays(1), -800, "Example Gym", "Day pass", "B1"));

        assertThat(report.pendingRemoved()).isZero();
        assertThat(report.pendingKept()).isZero();
        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.status()).isEqualTo(TransactionStatus.BOOKED);
            assertThat(t.noLongerReported()).isFalse();
        });
    }

    @Test
    void onlyPendingRowsInsideTheCoveredPeriodAndOfSourceBankAreTouched() {
        deliverBank(pending(DAY.minusDays(30), -100, "Example Gym", "Old"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(pending(DAY, -200, "Example Gym", "From a file")));

        BankDeliveryReport report = fromBank(DAY.minusDays(5));

        assertThat(report.pendingRemoved()).isZero();
        assertThat(count()).isEqualTo(2);

        // A fetch that reached back as far as the bank allows covers every pending row of the bank.
        assertThat(fromBank(null).pendingRemoved()).isEqualTo(1);
        assertThat(stored()).singleElement().satisfies(t -> assertThat(t.source()).isEqualTo(Source.CSV));
    }

    @Test
    void theDeliveryEntryPointNeverDeletesAnything() {
        deliverBank(pending(DAY, -800, "Example Gym", "Day pass"));

        deliverBank(booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"));

        assertThat(stored()).hasSize(2);
    }

    // ----- what the monthly review reads (issue #120)

    @Test
    void firstBookedIsTheEarliestBookedRowThatIsNotATransferAndStillReported() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        Account empty = accounts.addManual("Empty", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004");
        deliver(booked(LocalDate.of(2026, 3, 9), -1000, "Corner Grocery", "later", "r1"), booked(LocalDate.of(2026, 2, 5), -500, "Corner Grocery", "first", "r2"),
                pending(LocalDate.of(2026, 1, 2), -300, "Corner Grocery", "pending"));
        transactions.deliver(savings.id(), Source.CSV, List.of(booked(LocalDate.of(2026, 1, 1), 5000, "Sam Voorbeeld", "moved in", "s1"),
                booked(LocalDate.of(2026, 4, 1), 100, "Example Bank", "interest", "s2")));
        jdbc.sql("update transactions set is_transfer = 1 where reference = 's1'").update();

        Map<Long, LocalDate> first = transactions.firstBooked();

        assertThat(first).containsEntry(everyday.id(), LocalDate.of(2026, 2, 5)).containsEntry(savings.id(), LocalDate.of(2026, 4, 1))
                .doesNotContainKey(empty.id());
    }

    @Test
    void aRowTheSourceNoLongerReportsDoesNotMoveTheFirstBookedDate() {
        deliver(booked(LocalDate.of(2026, 3, 9), -1000, "Corner Grocery", "later", "r1"), booked(LocalDate.of(2026, 2, 5), -500, "Corner Grocery", "gone", "r2"));
        jdbc.sql("update transactions set no_longer_reported_at = '2026-06-01T00:00:00Z' where reference = 'r2'").update();

        assertThat(transactions.firstBooked()).containsEntry(everyday.id(), LocalDate.of(2026, 3, 9));
    }

    @Test
    void theReviewInboxCountOfAScopeAndRangeIsTheInboxRestrictedToThem() {
        Account company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        deliver(booked(LocalDate.of(2026, 5, 31), -100, "Corner Grocery", "before", "a"), booked(LocalDate.of(2026, 6, 1), -100, "Corner Grocery", "first day", "b"),
                booked(LocalDate.of(2026, 6, 30), -100, "Corner Grocery", "last day", "c"), booked(LocalDate.of(2026, 7, 1), -100, "Corner Grocery", "after", "d"),
                pending(LocalDate.of(2026, 6, 10), -100, "Corner Grocery", "pending"));
        transactions.deliver(company.id(), Source.CSV, List.of(booked(LocalDate.of(2026, 6, 10), -100, "Example Telecom", "business", "e")));

        assertThat(transactions.reviewInboxCount(Scope.PRIVATE, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30))).isEqualTo(2);
        assertThat(transactions.reviewInboxCount(Scope.BUSINESS, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30))).isEqualTo(1);
        assertThat(transactions.reviewInboxCount(Scope.PRIVATE, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEqualTo(4);
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) select id, '2026-06-02T00:00:00Z' from transactions where reference = 'b'").update();
        assertThat(transactions.reviewInboxCount(Scope.PRIVATE, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30))).as("a skipped row is not in the inbox")
                .isEqualTo(1);
    }

    @Test
    void theScopeAndRangeCountOnlyCountsRowsFromTheInboxStartDateOn() {
        deliver(booked(LocalDate.of(2026, 5, 31), -100, "Corner Grocery", "before", "a"), booked(LocalDate.of(2026, 6, 1), -100, "Corner Grocery", "first day", "b"),
                booked(LocalDate.of(2026, 6, 30), -100, "Corner Grocery", "last day", "c"));
        jdbc.sql("update review_inbox_start set start_date = '2026-06-15' where id = 1").update();

        assertThat(transactions.reviewInboxCount(Scope.PRIVATE, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31))).as("a month before the date holds none").isZero();
        assertThat(transactions.reviewInboxCount(Scope.PRIVATE, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30))).isEqualTo(1);
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(2);
    }

    @Test
    void anOlderTransferIsNotInTheOlderCountButTheSameRowFromTheStartDateOnStaysInTheInbox() {
        deliver(booked(LocalDate.of(2026, 5, 31), -100, "Corner Grocery", "older row", "a"), booked(LocalDate.of(2026, 5, 31), -500, "Example Energy", "older transfer", "t1"),
                booked(LocalDate.of(2026, 6, 15), -500, "Example Energy", "new transfer", "t2"));
        jdbc.sql("update review_inbox_start set start_date = '2026-06-15' where id = 1").update();
        jdbc.sql("update transactions set is_transfer = 1 where reference in ('t1', 't2')").update();

        assertThat(transactions.olderUncategorisedCount()).as("the older transfer has no category, so it is not counted").isEqualTo(1);
        assertThat(transactions.reviewInbox(0).items()).as("a transfer row stays in the inbox from the start date on").hasSize(1);
    }

    @Test
    void anOlderRowMarkedNotATransferIsCountedAgain() {
        deliver(booked(LocalDate.of(2026, 5, 31), -500, "Example Energy", "older transfer", "t1"));
        jdbc.sql("update review_inbox_start set start_date = '2026-06-15' where id = 1").update();
        jdbc.sql("update transactions set is_transfer = 1 where reference = 't1'").update();
        assertThat(transactions.olderUncategorisedCount()).isZero();

        jdbc.sql("update transactions set is_transfer = 0 where reference = 't1'").update();

        assertThat(transactions.olderUncategorisedCount()).isEqualTo(1);
    }

    @Test
    void anAccountWhoseWholeHistoryIsOlderThanTheStartDateAddsNothingToTheInbox() {
        Account imported = accounts.addManual("Imported", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        jdbc.sql("update review_inbox_start set start_date = '2026-06-01' where id = 1").update();

        transactions.deliver(imported.id(), Source.CSV, List.of(booked(LocalDate.of(2024, 1, 5), -100, "Corner Grocery", "x", "h1"),
                booked(LocalDate.of(2025, 12, 31), -200, "Corner Grocery", "y", "h2")));

        assertThat(transactions.reviewInboxCount()).isZero();
        assertThat(transactions.reviewInbox(0).items()).isEmpty();
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(2);
    }

    /** A clock the test can move: the store stamps what it sees with it. */
    private static final class MovableClock extends Clock {
        private Instant now;

        MovableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            this.now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    // ----- a reference the bank uses more than once (found in the code review of 23 December 2026)

    private void bankDelivers(DeliveredTransaction... batch) {
        transactions.deliverFromBank(everyday.id(), List.of(batch), null);
    }

    private List<String> amountsAndDescriptions() {
        return stored().stream().map(t -> t.bookingDate() + " " + t.amount().cents() + " " + t.description()).sorted().toList();
    }

    @Test
    void twoPaymentsUnderOneReferenceInOneFetchAreBothKeptInEitherOrderAndOnEverySync() {
        DeliveredTransaction groceries = booked(DAY, -1234, "Corner Grocery", "Groceries", "SAME");
        DeliveredTransaction energy = booked(DAY.plusDays(1), -10000, "Example Energy", "Energy bill", "SAME");
        List<String> both = List.of(DAY + " -1234 Groceries", DAY.plusDays(1) + " -10000 Energy bill");

        bankDelivers(groceries, energy);
        assertThat(amountsAndDescriptions()).isEqualTo(both);
        long energyId = stored().stream().filter(t -> t.amount().cents() == -10000).findFirst().orElseThrow().id();
        transactions.setNote(energyId, "About energy");

        bankDelivers(energy, groceries);
        bankDelivers(energy);
        bankDelivers(groceries, energy, groceries);

        assertThat(amountsAndDescriptions()).isEqualTo(both);
        assertThat(transactions.get(energyId).note()).isEqualTo("About energy");
        assertThat(transactions.get(energyId).amount().cents()).isEqualTo(-10000);
    }

    @Test
    void aReferenceUsedAgainLaterIsAnotherPaymentAndTheFirstOneKeepsItsNote() {
        bankDelivers(booked(DAY, -1234, "Corner Grocery", "Groceries", "0001"));
        long first = stored().getFirst().id();
        transactions.setNote(first, "About groceries");

        bankDelivers(booked(DAY.plusDays(20), -10000, "Example Energy", "Energy bill", "0001"));
        bankDelivers(booked(DAY.plusMonths(1), -1234, "Corner Grocery", "Groceries", "0001"));
        bankDelivers(booked(DAY.plusMonths(1), -1234, "Corner Grocery", "Groceries", "0001"));

        assertThat(stored()).hasSize(3);
        assertThat(transactions.get(first)).satisfies(t -> {
            assertThat(t.bookingDate()).isEqualTo(DAY);
            assertThat(t.amount().cents()).isEqualTo(-1234);
            assertThat(t.note()).isEqualTo("About groceries");
        });
    }

    @Test
    void twoPaymentsOfOneDayAndCounterpartyUnderOneReferenceAreTwo() {
        bankDelivers(booked(DAY, -250, "Corner Grocery", "Coffee", "SAME"), booked(DAY, -400, "Corner Grocery", "Lunch", "SAME"));
        bankDelivers(booked(DAY, -400, "Corner Grocery", "Lunch", "SAME"), booked(DAY, -250, "Corner Grocery", "Coffee", "SAME"));

        assertThat(amountsAndDescriptions()).isEqualTo(List.of(DAY + " -250 Coffee", DAY + " -400 Lunch"));
    }

    @Test
    void aBookedPaymentTheBankCorrectsUnderItsReferenceStaysOneTransaction() {
        bankDelivers(booked(DAY, -1234, "Corner Grocery", "Groceries", "REF-1"));
        long id = stored().getFirst().id();

        bankDelivers(booked(DAY, -1299, "Corner Grocery", "Groceries and bags", "REF-1"));
        bankDelivers(booked(DAY, -1299, "Corner Grocery Centre", "Groceries", "REF-1"));
        transactions.deliverFromBank(everyday.id(), List.of(booked(DAY.plusDays(1), -1299, "Corner Grocery Centre", "Groceries", "REF-1")), DAY.minusDays(3));

        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo(id);
            assertThat(t.bookingDate()).isEqualTo(DAY.plusDays(1));
            assertThat(t.amount().cents()).isEqualTo(-1299);
        });
    }

    @Test
    void aPendingPaymentBookedUnderAReferenceAnotherPaymentHoldsStaysOneTransactionWithItsNote() {
        bankDelivers(booked(DAY, -1234, "Corner Grocery", "Groceries", "SAME"), pending(DAY.plusDays(1), -10000, "Example Energy", "Energy bill"));
        long energy = stored().stream().filter(t -> t.amount().cents() == -10000).findFirst().orElseThrow().id();
        transactions.setNote(energy, "About energy");

        DeliveredTransaction bookedEnergy = booked(DAY.plusDays(2), -10000, "Example Energy", "Energy bill", "SAME");
        bankDelivers(booked(DAY, -1234, "Corner Grocery", "Groceries", "SAME"), bookedEnergy);
        bankDelivers(bookedEnergy);

        assertThat(stored()).hasSize(2);
        assertThat(transactions.get(energy)).satisfies(t -> {
            assertThat(t.pending()).isFalse();
            assertThat(t.note()).isEqualTo("About energy");
        });
    }

    /** As the bank client stores it: {@code raw} is the bank's own item, which names the reference. */
    private static DeliveredTransaction fromTheBank(LocalDate date, TransactionStatus status, String description) {
        return new DeliveredTransaction(date, null, -1234, "EUR", "Corner Grocery", SHOP_IBAN, description, status, "0001",
                "{\"entry_reference\":\"0001\",\"status\":\"" + status + "\"}");
    }

    @Test
    void theSecondOfTwoEqualPaymentsUnderOneReferenceIsStillItselfWhenTheBankNoLongerListsTheFirst() {
        DeliveredTransaction first = fromTheBank(DAY, TransactionStatus.BOOKED, "Groceries");
        DeliveredTransaction second = fromTheBank(DAY.plusDays(5), TransactionStatus.BOOKED, "Groceries");
        bankDelivers(first, second);
        long id = stored().stream().filter(t -> t.bookingDate().equals(DAY)).findFirst().orElseThrow().id();
        transactions.setNote(id, "About the first");

        bankDelivers(second);
        bankDelivers(second);

        assertThat(stored()).extracting(Transaction::bookingDate).containsExactlyInAnyOrder(DAY, DAY.plusDays(5));
        assertThat(transactions.get(id)).satisfies(t -> {
            assertThat(t.bookingDate()).isEqualTo(DAY);
            assertThat(t.note()).isEqualTo("About the first");
        });
    }

    @Test
    void aPendingPaymentUnderAReferenceAnotherOneIsBookedWithStaysAndIsBookedInItsPlace() {
        DeliveredTransaction lunch = fromTheBank(DAY, TransactionStatus.PENDING, "Lunch");
        bankDelivers(fromTheBank(DAY, TransactionStatus.PENDING, "Groceries"), lunch);
        long pending = stored().stream().filter(t -> t.description().equals("Lunch")).findFirst().orElseThrow().id();
        transactions.setNote(pending, "About lunch");

        bankDelivers(fromTheBank(DAY.plusDays(1), TransactionStatus.BOOKED, "Groceries"), lunch);
        bankDelivers(lunch);
        assertThat(stored()).extracting(t -> t.description() + (t.pending() ? " pending" : "")).containsExactlyInAnyOrder("Groceries", "Lunch pending");

        bankDelivers(fromTheBank(DAY.plusDays(2), TransactionStatus.BOOKED, "Lunch"));
        assertThat(stored()).extracting(t -> t.bookingDate() + " " + t.description()).containsExactlyInAnyOrder(DAY.plusDays(1) + " Groceries", DAY.plusDays(2) + " Lunch");
        assertThat(transactions.get(pending)).satisfies(t -> {
            assertThat(t.pending()).isFalse();
            assertThat(t.note()).isEqualTo("About lunch");
        });
    }

    @Test
    void aCorrectionOfTheSecondOfTwoEqualPaymentsUnderOneReferenceChangesTheSecond() {
        bankDelivers(fromTheBank(DAY, TransactionStatus.BOOKED, "Groceries"), fromTheBank(DAY.plusDays(5), TransactionStatus.BOOKED, "Groceries"));
        long first = stored().stream().filter(t -> t.bookingDate().equals(DAY)).findFirst().orElseThrow().id();
        transactions.setNote(first, "About the first");

        transactions.deliverFromBank(everyday.id(), List.of(fromTheBank(DAY.plusDays(5), TransactionStatus.BOOKED, "Groceries and bags")), DAY.minusDays(3));

        assertThat(stored()).extracting(t -> t.bookingDate() + " " + t.description()).containsExactlyInAnyOrder(DAY + " Groceries", DAY.plusDays(5) + " Groceries and bags");
        assertThat(transactions.get(first).note()).isEqualTo("About the first");
    }

    @Test
    void anEqualPaymentUnderTheReferenceOfOneTheBankWasNotAskedForAgainIsAnotherPayment() {
        bankDelivers(fromTheBank(DAY, TransactionStatus.BOOKED, "Groceries"));

        transactions.deliverFromBank(everyday.id(), List.of(fromTheBank(DAY.plusDays(7), TransactionStatus.BOOKED, "Groceries")), DAY.plusDays(1));

        assertThat(stored()).extracting(Transaction::bookingDate).containsExactlyInAnyOrder(DAY, DAY.plusDays(7));
    }

    @Test
    void aPendingPaymentTheBankStillListsIsNotTakenOverByAThirdOneUnderTheReferenceInEitherOrder() {
        DeliveredTransaction lunch = fromTheBank(DAY, TransactionStatus.PENDING, "Lunch");
        DeliveredTransaction coffee = fromTheBank(DAY.plusDays(1), TransactionStatus.PENDING, "Coffee");
        bankDelivers(lunch, coffee);
        bankDelivers(fromTheBank(DAY, TransactionStatus.BOOKED, "Lunch"), coffee);

        DeliveredTransaction third = fromTheBank(DAY.plusDays(2), TransactionStatus.BOOKED, "Coffee");
        transactions.deliverFromBank(everyday.id(), List.of(third, coffee), DAY.plusDays(1));
        transactions.deliverFromBank(everyday.id(), List.of(coffee, third), DAY.plusDays(1));

        assertThat(stored()).extracting(t -> t.bookingDate() + " " + t.description() + (t.pending() ? " pending" : ""))
                .containsExactlyInAnyOrder(DAY + " Lunch", DAY.plusDays(1) + " Coffee pending", DAY.plusDays(2) + " Coffee");
    }

    private static DeliveredTransaction shared(LocalDate date, long cents, String counterparty, TransactionStatus status, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, SHOP_IBAN, "Fictional", status, reference,
                "{\"entry_reference\":\"" + reference + "\"}");
    }

    private List<String> rows() {
        return stored().stream().map(t -> t.bookingDate() + " " + t.shownCounterparty() + (t.pending() ? " pending" : "")).sorted().toList();
    }

    @Test
    void aPaymentThatSharesAReferenceIsFoundAgainWhenItsHolderIsBookedUnderAnotherOne() {
        DeliveredTransaction energy = shared(DAY, -10000, "Example Energy", TransactionStatus.BOOKED, "R1");
        bankDelivers(shared(DAY, -1234, "Corner Grocery", TransactionStatus.PENDING, "R1"), energy);
        long id = stored().stream().filter(t -> t.amount().cents() == -10000).findFirst().orElseThrow().id();
        transactions.setNote(id, "About energy");

        bankDelivers(shared(DAY.plusDays(1), -1234, "Corner Grocery", TransactionStatus.BOOKED, "R2"));
        bankDelivers(energy);
        bankDelivers(energy);

        assertThat(rows()).containsExactly(DAY + " Example Energy", DAY.plusDays(1) + " Corner Grocery");
        assertThat(transactions.get(id).note()).isEqualTo("About energy");
    }

    @Test
    void aPaymentThatSharesAReferenceIsFoundAgainWhenItsPendingHolderIsNoLongerReported() {
        DeliveredTransaction energy = shared(DAY, -10000, "Example Energy", TransactionStatus.BOOKED, "R1");
        bankDelivers(shared(DAY, -1234, "Corner Grocery", TransactionStatus.PENDING, "R1"), energy);

        bankDelivers();
        assertThat(rows()).as("the pending one is gone").containsExactly(DAY + " Example Energy");
        bankDelivers(energy);
        bankDelivers(energy);

        assertThat(rows()).containsExactly(DAY + " Example Energy");
    }

    @Test
    void twoPendingPaymentsUnderOneReferenceBookedTogetherAreTwoOnEverySyncInEitherOrder() {
        for (boolean turned : new boolean[] {false, true}) {
            String reference = turned ? "T1" : "R1";
            LocalDate day = turned ? DAY.plusDays(30) : DAY;
            bankDelivers(shared(day, -1234, "Corner Grocery", TransactionStatus.PENDING, reference), shared(day, -10000, "Example Energy", TransactionStatus.PENDING, reference));
            DeliveredTransaction grocery = shared(day.plusDays(1), -1234, "Corner Grocery", TransactionStatus.BOOKED, reference);
            DeliveredTransaction energy = shared(day.plusDays(1), -10000, "Example Energy", TransactionStatus.BOOKED, reference);
            List<DeliveredTransaction> both = turned ? List.of(energy, grocery) : List.of(grocery, energy);
            transactions.deliverFromBank(everyday.id(), both, day);
            assertThat(jdbc.sql("select count(*) from transactions where reference = ?").param(reference).query(Integer.class).single())
                    .as("the one that held the reference keeps it").isEqualTo(1);
            transactions.deliverFromBank(everyday.id(), both, day);
            transactions.deliverFromBank(everyday.id(), List.of(grocery), day);
            transactions.deliverFromBank(everyday.id(), List.of(energy), day);
        }

        assertThat(rows()).containsExactly(DAY.plusDays(1) + " Corner Grocery", DAY.plusDays(1) + " Example Energy",
                DAY.plusDays(31) + " Corner Grocery", DAY.plusDays(31) + " Example Energy");
    }

    @Test
    void aCorrectionThatEqualsARowWithoutAReferenceNeverBreaksTheUniqueIndex() {
        bankDelivers(fromTheBank(DAY, TransactionStatus.BOOKED, "Groceries"), fromTheBank(DAY.plusDays(5), TransactionStatus.BOOKED, "Groceries"));
        deliver(new DeliveredTransaction(DAY.plusDays(5), null, -1234, "EUR", "Corner Grocery", SHOP_IBAN, "Groceries and bags", TransactionStatus.BOOKED, null, "csv"));

        transactions.deliverFromBank(everyday.id(), List.of(fromTheBank(DAY.plusDays(5), TransactionStatus.BOOKED, "Groceries and bags")), DAY.minusDays(3));

        assertThat(stored()).hasSize(3);
    }

    @Test
    void twoEqualPaymentsOfOneDayUnderTwoReferencesThatOthersHoldAreTwo() {
        bankDelivers(shared(DAY, -1234, "Corner Grocery", TransactionStatus.BOOKED, "R1"), shared(DAY, -5000, "Example Telecom", TransactionStatus.BOOKED, "R2"));
        DeliveredTransaction one = shared(DAY.plusDays(20), -10000, "Example Energy", TransactionStatus.BOOKED, "R1");
        DeliveredTransaction two = shared(DAY.plusDays(20), -10000, "Example Energy", TransactionStatus.BOOKED, "R2");

        bankDelivers(one, two);
        bankDelivers(two, one);
        bankDelivers(two);

        assertThat(rows()).containsExactly(DAY + " Corner Grocery", DAY + " Example Telecom", DAY.plusDays(20) + " Example Energy", DAY.plusDays(20) + " Example Energy");
    }

    /** As {@link #fromTheBank} but with its own amount and reference, for payments that share one. */
    private static DeliveredTransaction underReference(String reference, LocalDate date, TransactionStatus status, long cents, String description) {
        return new DeliveredTransaction(date, null, cents, "EUR", cents == -10000 ? "Example Energy" : "Corner Grocery", SHOP_IBAN, description, status, reference,
                "{\"entry_reference\":\"" + reference + "\",\"status\":\"" + status + "\"}");
    }

    @Test
    void aPaymentKeptWithoutItsReferenceIsNotStoredAgainWhenTheHolderBecameBookedUnderAnotherReference() {
        DeliveredTransaction energy = underReference("R1", DAY, TransactionStatus.BOOKED, -10000, "Energy bill");
        bankDelivers(underReference("R1", DAY, TransactionStatus.PENDING, -1234, "Groceries"), energy);
        long energyId = stored().stream().filter(t -> t.amount().cents() == -10000).findFirst().orElseThrow().id();
        transactions.setNote(energyId, "About energy");

        bankDelivers(underReference("R2", DAY.plusDays(1), TransactionStatus.BOOKED, -1234, "Groceries"));
        bankDelivers(energy);
        bankDelivers(energy);

        assertThat(stored()).hasSize(2);
        assertThat(transactions.get(energyId).note()).isEqualTo("About energy");
    }

    @Test
    void aPaymentKeptWithoutItsReferenceIsNotStoredAgainWhenTheHolderWasRemovedAsNoLongerReported() {
        DeliveredTransaction energy = underReference("R1", DAY, TransactionStatus.BOOKED, -10000, "Energy bill");
        bankDelivers(underReference("R1", DAY, TransactionStatus.PENDING, -1234, "Groceries"), energy);
        long energyId = stored().stream().filter(t -> t.amount().cents() == -10000).findFirst().orElseThrow().id();
        transactions.setNote(energyId, "About energy");

        transactions.deliverFromBank(everyday.id(), List.of(energy), DAY.minusDays(1));
        assertThat(stored()).hasSize(1);
        transactions.deliverFromBank(everyday.id(), List.of(energy), DAY.minusDays(1));

        assertThat(stored()).singleElement().satisfies(t -> assertThat(t.note()).isEqualTo("About energy"));
    }

    @Test
    void theHolderOfAReferenceKeepsItWhenItIsBookedAfterTheOtherOneInEitherOrder() {
        DeliveredTransaction lunch = underReference("R1", DAY, TransactionStatus.PENDING, -1234, "Lunch");
        DeliveredTransaction coffee = underReference("R1", DAY, TransactionStatus.PENDING, -1234, "Coffee");
        bankDelivers(lunch, coffee);
        DeliveredTransaction bookedLunch = underReference("R1", DAY.plusDays(1), TransactionStatus.BOOKED, -1234, "Lunch");
        DeliveredTransaction bookedCoffee = underReference("R1", DAY.plusDays(1), TransactionStatus.BOOKED, -1234, "Coffee");

        bankDelivers(bookedCoffee, bookedLunch);
        bankDelivers(bookedLunch);
        bankDelivers(bookedCoffee);
        bankDelivers(bookedLunch, bookedCoffee);

        assertThat(stored()).extracting(t -> t.bookingDate() + " " + t.description() + (t.pending() ? " pending" : ""))
                .containsExactlyInAnyOrder(DAY.plusDays(1) + " Lunch", DAY.plusDays(1) + " Coffee");
    }

    @Test
    void aSharedPaymentThatChangesItsDateNextToAnEqualPaymentWithoutAReferenceKeepsBothSyncsWorking() {
        bankDelivers(underReference("R1", DAY, TransactionStatus.BOOKED, -1234, "Groceries"), underReference("R1", DAY, TransactionStatus.BOOKED, -10000, "Energy bill"));
        transactions.deliver(everyday.id(), Source.CSV, java.util.stream.Stream.of(new DeliveredTransaction(DAY.plusDays(1), null, -10000, "EUR",
                "Example Energy", SHOP_IBAN, "Energy bill", TransactionStatus.BOOKED, null, "")));

        DeliveredTransaction corrected = underReference("R1", DAY.plusDays(1), TransactionStatus.BOOKED, -10000, "Energy bill");
        transactions.deliverFromBank(everyday.id(), List.of(corrected), DAY.minusDays(1));
        transactions.deliverFromBank(everyday.id(), List.of(corrected), DAY.minusDays(1));

        assertThat(stored()).hasSize(3);
    }

    @Test
    void aKeptPaymentTheBankCorrectsAfterTheHolderIsGoneStaysOneWithItsNote() {
        bankDelivers(underReference("R1", DAY, TransactionStatus.PENDING, -1234, "Groceries"), underReference("R1", DAY, TransactionStatus.BOOKED, -10000, "Energy bill"));
        long energy = stored().stream().filter(t -> t.amount().cents() == -10000).findFirst().orElseThrow().id();
        transactions.setNote(energy, "About energy");
        transactions.deliverFromBank(everyday.id(), List.of(), DAY.minusDays(1));
        assertThat(stored()).as("the pending one is gone").hasSize(1);

        transactions.deliverFromBank(everyday.id(), List.of(underReference("R1", DAY, TransactionStatus.BOOKED, -10000, "Energy bill June")), DAY.minusDays(1));

        assertThat(stored()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo(energy);
            assertThat(t.description()).isEqualTo("Energy bill June");
            assertThat(t.note()).isEqualTo("About energy");
        });
    }

    @Test
    void aPendingPaymentWithAReferenceThatIsBookedUnderASharedOneTakesAFreePlace() {
        bankDelivers(underReference("R1", DAY.minusDays(20), TransactionStatus.BOOKED, -1234, "Groceries"));
        bankDelivers(underReference("P9", DAY, TransactionStatus.PENDING, -10000, "Energy bill"));
        deliver(new DeliveredTransaction(DAY, null, -10000, "EUR", "Example Energy", SHOP_IBAN, "Energy bill", TransactionStatus.BOOKED, null, "{\"entry_reference\":\"OTHER\"}"));

        bankDelivers(underReference("R1", DAY, TransactionStatus.BOOKED, -10000, "Energy bill"));

        assertThat(stored()).hasSize(3).noneMatch(Transaction::pending);
    }
}
