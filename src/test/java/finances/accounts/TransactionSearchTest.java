package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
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

/** Search, filters and totals of the transactions store (issue #84), on a real migrated SQLite file. Fictional data only. */
class TransactionSearchTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate OCTOBER_END = LocalDate.of(2026, 10, 31);

    private TransactionService transactions;
    private TransferService transfers;
    private JdbcClient jdbc;
    private Account everyday;
    private Account business;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        AccountService accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, new DataSourceTransactionManager(dataSource));
        transfers = new TransferService(jdbc, CLOCK, new DataSourceTransactionManager(dataSource));
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        business = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
    }

    private static DeliveredTransaction booked(LocalDate date, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, "NL10SHOP0000000101", description,
                TransactionStatus.BOOKED, reference, "raw");
    }

    private void deliver(Account account, DeliveredTransaction... batch) {
        transactions.deliver(account.id(), Source.CSV, List.of(batch));
    }

    private List<String> found(TransactionFilter filter) {
        return transactions.search(filter, 0).items().stream().map(t -> t.shownDescription()).toList();
    }

    private static TransactionFilter text(String text) {
        return new TransactionFilter(text, null, null, null, null, null, null, null);
    }

    // ----- search

    @Test
    void searchFindsTheCleanCounterpartyTheDeliveredTextAndTheCleanDescriptionInAnyCaseAndNothingElse() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "one", "S1"),
                booked(LocalDate.of(2026, 10, 2), -100, null, "BEA CORNER GROCERY 12.10.26 two", "S2"),
                booked(LocalDate.of(2026, 10, 3), -100, "Example Gym", "Visit to the corner three", "S3"),
                booked(LocalDate.of(2026, 10, 4), -100, "Example Energy", "four", "S4"));

        assertThat(found(text("corner"))).containsExactlyInAnyOrder("one", "BEA CORNER GROCERY 12.10.26 two", "Visit to the corner three");
        assertThat(found(text("  CORNER GROCERY "))).containsExactlyInAnyOrder("one", "BEA CORNER GROCERY 12.10.26 two");
        assertThat(found(text("example energy"))).containsExactly("four");
    }

    @Test
    void searchAlsoReadsWhatTheBankDeliveredWhenTheCleanTextLeftItOut() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Telecom", "Invoice 2026-10 via Example Pay", "D1"));
        jdbc.sql("update transactions set clean_description = 'Invoice' where reference = 'D1'").update();

        assertThat(found(text("example pay"))).hasSize(1);
        assertThat(found(text("invoice"))).hasSize(1);
    }

    // ----- accents and any case of a letter (issue #135)

    @Test
    void searchIgnoresAccentsAndTheCaseOfAnyLetterBothWays() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Caf\u00e9 Voorbeeld", "one", "A1"),
                booked(LocalDate.of(2026, 10, 2), -100, "Example Gym", "M\u00dcLLER Example two", "A2"),
                booked(LocalDate.of(2026, 10, 3), -100, "Example Gym", "Stra\u00dfe three", "A3"),
                booked(LocalDate.of(2026, 10, 4), -100, "Example Gym", "plain four", "A4"));

        assertThat(found(text("cafe"))).containsExactly("one");
        assertThat(found(text("CAF\u00c9"))).containsExactly("one");
        assertThat(found(text("caf\u00e9"))).containsExactly("one");
        assertThat(found(text("muller"))).containsExactly("M\u00dcLLER Example two");
        assertThat(found(text("m\u00fcller"))).containsExactly("M\u00dcLLER Example two");
        assertThat(found(text("strasse"))).containsExactly("Stra\u00dfe three");
        assertThat(found(text("plain"))).containsExactly("plain four");
        assertThat(transactions.totals(text("cafe")).count()).isEqualTo(1);
    }

    @Test
    void searchFindsAnAccentedCleanTextAndTheTextAHandWriteChangedAfterwards() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Telecom", "Invoice 2026-10", "B1"));
        assertThat(found(text("invoice"))).hasSize(1);
        assertThat(jdbc.sql("select search_text from transactions where reference = 'B1'").query(String.class).single()).contains("invoice");

        // The texts are written by a path that knows nothing about the search column: the trigger makes it follow, so no stale text is searched.
        jdbc.sql("update transactions set clean_description = 'Factuur voor caf\u00e9' where reference = 'B1'").update();
        assertThat(jdbc.sql("select search_text from transactions where reference = 'B1'").query(String.class).optional()).as("set back, not derived yet").isEmpty();
        assertThat(found(text("cafe"))).hasSize(1);
        assertThat(found(text("factuur"))).hasSize(1);
        jdbc.sql("update transactions set description = 'Other', clean_description = null where reference = 'B1'").update();
        assertThat(found(text("cafe"))).as("the old text is gone").isEmpty();
        assertThat(found(text("other"))).hasSize(1);
    }

    @Test
    void aRowNotDerivedYetIsStillFoundByItsDeliveredTextAndRowsOfAnOlderDatabaseAreDerivedBySearch() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Caf\u00e9 Voorbeeld", "one", "C1"));
        jdbc.sql("update transactions set search_text = null").update(); // what an older backup holds after the migration

        assertThat(found(text("Caf\u00e9"))).as("found in the delivered text before any derivation").hasSize(1);
        assertThat(jdbc.sql("select search_text from transactions").query(String.class).optional()).as("the finder derives, not only reads").hasValue("cafe voorbeeld\none");
        assertThat(found(text("cafe"))).hasSize(1);
    }

    @Test
    void aSearchStillWorksWhenTheDerivationCannotWrite() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "Day pass", "W1"));
        jdbc.sql("update transactions set search_text = null").update();
        // What a long write of a sync does to the derivation: it fails (a busy database); the page must still show the rows.
        jdbc.sql("create trigger refuse_search_text before update of search_text on transactions begin select raise(abort, 'busy'); end").update();

        assertThat(found(text("pass"))).containsExactly("Day pass");
        assertThat(transactions.totals(text("pass")).count()).isEqualTo(1);
    }

    @Test
    void derivingTouchesNothingTheOwnerEnteredAndStoresNothingTwice() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Caf\u00e9 Voorbeeld", "one", "D1"));
        long id = jdbc.sql("select id from transactions where reference = 'D1'").query(Long.class).single();
        transactions.setNote(id, "my note");
        jdbc.sql("update transactions set search_text = null").update();

        transactions.deriveSearchText();
        transactions.deriveSearchText();

        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select note from transaction_note where transaction_id = ?").param(id).query(String.class).single()).isEqualTo("my note");
        assertThat(jdbc.sql("select count(*) from transactions where search_text is null").query(Long.class).single()).isZero();
    }

    @Test
    void aPercentSignAndAnUnderscoreInTheSearchMatchOnlyThemselves() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "Discount 50% today", "P1"),
                booked(LocalDate.of(2026, 10, 2), -100, "Example Gym", "Discount 500 today", "P2"),
                booked(LocalDate.of(2026, 10, 3), -100, "Example Gym", "Ref a_b", "P3"),
                booked(LocalDate.of(2026, 10, 4), -100, "Example Gym", "Ref axb", "P4"),
                booked(LocalDate.of(2026, 10, 5), -100, "Example Gym", "Path c\\d", "P5"));

        assertThat(found(text("50%"))).containsExactly("Discount 50% today");
        assertThat(found(text("_"))).containsExactly("Ref a_b");
        assertThat(found(text("a_b"))).containsExactly("Ref a_b");
        assertThat(found(text("c\\d"))).containsExactly("Path c\\d");
        assertThat(found(text("%"))).containsExactly("Discount 50% today");
    }

    @Test
    void aSearchPhraseWithAQuoteIsDataAndNeverSql() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "Day pass", "Q1"));

        assertThat(found(text("'; drop table transactions; --"))).isEmpty();
        assertThat(found(text("pass"))).hasSize(1);
    }

    @Test
    void aTooLongPhraseIsCutAndABlankOneDoesNotNarrow() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "Day pass", "L1"));

        assertThat(new TransactionFilter("x".repeat(500), null, null, null, null, null, null, null).text()).hasSize(TransactionFilter.MAX_TEXT_LENGTH);
        assertThat(found(text("   "))).hasSize(1);
        assertThat(text("  ").isEmpty()).isTrue();
    }

    // ----- the IBAN of the counterparty and several accounts (issue #136)

    private static DeliveredTransaction bookedFrom(String iban, String description, String reference) {
        return new DeliveredTransaction(LocalDate.of(2026, 10, 1), null, -100, "EUR", "Someone", iban, description, TransactionStatus.BOOKED,
                reference, "raw");
    }

    @Test
    void aPhraseThatReadsAsAnIbanFindsTheCounterpartyByItWithOrWithoutSpacesAndAnyCase() {
        deliver(everyday,
                bookedFrom("NL80SHOP0000000102", "second", "I1"),
                bookedFrom("NL53SHOP0000000103", "third", "I2"),
                bookedFrom("NL80 SHOP 0000 000102", "second spaced", "I3"),
                bookedFrom(null, "no iban", "I4"));

        assertThat(found(text("NL80SHOP0000000102"))).containsExactlyInAnyOrder("second", "second spaced");
        assertThat(found(text("nl80 shop 0000000102"))).containsExactlyInAnyOrder("second", "second spaced");
        assertThat(found(text("NL53SHOP"))).containsExactly("third");
        assertThat(found(text("NL99SHOP"))).isEmpty();
    }

    @Test
    void aPhraseThatDoesNotReadAsAnIbanNeverReachesTheIbanColumn() {
        deliver(everyday,
                bookedFrom("NL80SHOP0000000102", "one", "J1"),
                bookedFrom("NL53SHOP0000000103", "two", "J2"));

        assertThat(found(text("nl"))).isEmpty();
        assertThat(found(text("shop"))).isEmpty();
        assertThat(found(text("NL8"))).isEmpty();
        assertThat(found(text("0000000102"))).isEmpty();
        assertThat(text("NL80").ibanPhrase()).isEqualTo("NL80");
        assertThat(text("nl 80 shop").ibanPhrase()).isEqualTo("NL80SHOP");
        assertThat(text("NL8").ibanPhrase()).isNull();
        assertThat(text("Corner Grocery").ibanPhrase()).isNull();
        assertThat(TransactionFilter.none().ibanPhrase()).isNull();
    }

    @Test
    void anIbanPhraseStillFindsTheTextItAlwaysFound() {
        deliver(everyday, bookedFrom("NL80SHOP0000000102", "paid to nl80shop for a gift", "K1"));

        assertThat(found(text("nl80shop"))).containsExactly("paid to nl80shop for a gift");
    }

    @Test
    void severalAccountsListTheRowsOfAnyOfThemAndTheTotalsFollow() {
        Account savings = new AccountService(jdbc, CLOCK).addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "everyday", "M1"));
        deliver(business, booked(LocalDate.of(2026, 10, 2), -200, "Example Gym", "company", "M2"));
        deliver(savings, booked(LocalDate.of(2026, 10, 3), -400, "Example Gym", "savings", "M3"));

        TransactionFilter two = new TransactionFilter(null, null, null, null, null, null, null, null, null, List.of(everyday.id(), savings.id()));

        assertThat(found(two)).containsExactlyInAnyOrder("everyday", "savings");
        assertThat(transactions.totals(two).count()).isEqualTo(2);
        assertThat(transactions.totals(two).outgoing().cents()).isEqualTo(-500);
        assertThat(two.isEmpty()).isFalse();
        // Another part still narrows with AND, and an unknown account lists nothing of its own.
        assertThat(found(new TransactionFilter(null, null, Scope.PRIVATE, null, null, null, null, null, null,
                List.of(everyday.id(), business.id())))).containsExactly("everyday");
        assertThat(found(new TransactionFilter(null, null, null, null, null, null, null, null, null, List.of(999_999L, 888_888L)))).isEmpty();
    }

    @Test
    void severalAccountsAndAnAccountAreAllListed() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "everyday", "N1"));
        deliver(business, booked(LocalDate.of(2026, 10, 2), -200, "Example Gym", "company", "N2"));

        assertThat(found(new TransactionFilter(null, everyday.id(), null, null, null, null, null, null, null, List.of(business.id()))))
                .containsExactlyInAnyOrder("everyday", "company");
    }

    // ----- the filters

    @Test
    void accountScopeDatesDirectionAndAmountEachNarrowAndCombineWithAnd() {
        deliver(everyday,
                booked(OCTOBER_END, -1234, "Corner Grocery", "groceries", "F1"),
                booked(LocalDate.of(2026, 10, 30), 10000, "Example Client BV", "invoice", "F2"),
                booked(LocalDate.of(2026, 11, 1), -5000, "Example Energy", "energy", "F3"));
        deliver(business, booked(OCTOBER_END, -2000, "Example Insurance", "insurance", "F4"));
        long everydayId = everyday.id();

        assertThat(found(new TransactionFilter(null, everydayId, null, null, null, null, null, null))).hasSize(3);
        assertThat(found(new TransactionFilter(null, null, Scope.BUSINESS, null, null, null, null, null))).containsExactly("insurance");
        assertThat(found(new TransactionFilter(null, null, null, OCTOBER_END, OCTOBER_END, null, null, null)))
                .containsExactlyInAnyOrder("groceries", "insurance");
        assertThat(found(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 31), null, null, null, null))).hasSize(3);
        assertThat(found(new TransactionFilter(null, null, null, null, LocalDate.of(2026, 10, 30), null, null, null))).containsExactly("invoice");
        assertThat(found(new TransactionFilter(null, null, null, null, null, TransactionFilter.Direction.IN, null, null))).containsExactly("invoice");
        assertThat(found(new TransactionFilter(null, null, null, null, null, TransactionFilter.Direction.OUT, null, null))).hasSize(3);
        assertThat(found(new TransactionFilter(null, everydayId, null, OCTOBER_END, OCTOBER_END, TransactionFilter.Direction.OUT, null, null)))
                .containsExactly("groceries");
        assertThat(found(new TransactionFilter("corner", null, Scope.PRIVATE, null, null, null, null, 1234L))).containsExactly("groceries");
        assertThat(found(new TransactionFilter(null, 999_999L, null, null, null, null, null, null))).isEmpty();
    }

    @Test
    void theEdgesOfTheAmountRangeAreIncludedAndItReadsTheSizeWhicheverWayTheMoneyWent() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -1234, "Corner Grocery", "minus 12.34", "A1"),
                booked(LocalDate.of(2026, 10, 2), 1234, "Example Client BV", "plus 12.34", "A2"),
                booked(LocalDate.of(2026, 10, 3), -5000, "Example Energy", "minus 50.00", "A3"),
                booked(LocalDate.of(2026, 10, 4), -5001, "Example Energy", "minus 50.01", "A4"),
                booked(LocalDate.of(2026, 10, 5), -1233, "Example Energy", "minus 12.33", "A5"));

        assertThat(found(new TransactionFilter(null, null, null, null, null, null, 1234L, 5000L)))
                .containsExactlyInAnyOrder("minus 12.34", "plus 12.34", "minus 50.00");
        assertThat(found(new TransactionFilter(null, null, null, null, null, TransactionFilter.Direction.OUT, 1234L, 5000L)))
                .containsExactlyInAnyOrder("minus 12.34", "minus 50.00");
    }

    @Test
    void neitherDirectionFindsAZeroAmount() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), 0, "Example Gym", "zero", "Z1"),
                booked(LocalDate.of(2026, 10, 2), 100, "Example Gym", "plus", "Z2"));

        assertThat(found(new TransactionFilter(null, null, null, null, null, TransactionFilter.Direction.IN, null, null))).containsExactly("plus");
        assertThat(found(new TransactionFilter(null, null, null, null, null, TransactionFilter.Direction.OUT, null, null))).isEmpty();
    }

    // ----- totals

    @Test
    void totalsCountEverythingButAddOnlyBookedMoneyInCents() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), 10000, "Example Client BV", "invoice", "T1"),
                booked(LocalDate.of(2026, 10, 2), -1234, "Corner Grocery", "groceries", "T2"),
                booked(LocalDate.of(2026, 10, 3), -123456, "Example Landlord", "rent", "T3"),
                new DeliveredTransaction(LocalDate.of(2026, 10, 4), null, -1000, "EUR", "Example Gym", null, "pending pass",
                        TransactionStatus.PENDING, null, "raw"));

        TransactionTotals totals = transactions.totals(TransactionFilter.none());

        assertThat(totals.count()).isEqualTo(4);
        assertThat(totals.pendingCount()).isEqualTo(1);
        assertThat(totals.incoming()).isEqualTo(Money.eur(10000));
        assertThat(totals.outgoing()).isEqualTo(Money.eur(-124690));
    }

    @Test
    void totalsFollowTheFilterAndAnEmptySetIsZero() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), 10000, "Example Client BV", "invoice", "E1"));
        deliver(business, booked(LocalDate.of(2026, 10, 1), -700, "Example Insurance", "insurance", "E2"));

        TransactionTotals business = transactions.totals(new TransactionFilter(null, null, Scope.BUSINESS, null, null, null, null, null));
        assertThat(business.count()).isEqualTo(1);
        assertThat(business.incoming()).isEqualTo(Money.eur(0));
        assertThat(business.outgoing()).isEqualTo(Money.eur(-700));

        TransactionTotals none = transactions.totals(text("nothing like this"));
        assertThat(none.count()).isZero();
        assertThat(none.incoming()).isEqualTo(Money.eur(0));
        assertThat(none.outgoing()).isEqualTo(Money.eur(0));
    }

    // ----- paging

    @Test
    void aFilteredSetPagesAndTheTotalsCountTheWholeSetNotThePage() {
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i <= TransactionService.PAGE_SIZE; i++) {
            many.add(booked(LocalDate.of(2026, 1, 1).plusDays(i), -100, "Corner Grocery", "item " + i, "G" + i));
        }
        many.add(booked(LocalDate.of(2026, 10, 1), -100, "Example Energy", "other", "O1"));
        deliver(everyday, many.toArray(new DeliveredTransaction[0]));
        TransactionFilter grocery = text("corner grocery");

        TransactionPage first = transactions.search(grocery, 0);
        TransactionPage second = transactions.search(grocery, 1);

        assertThat(first.items()).hasSize(TransactionService.PAGE_SIZE);
        assertThat(first.hasNext()).isTrue();
        assertThat(second.items()).hasSize(1);
        assertThat(second.hasNext()).isFalse();
        assertThat(second.items().getFirst().shownDescription()).isEqualTo("item 0");
        assertThat(transactions.totals(grocery).count()).isEqualTo(TransactionService.PAGE_SIZE + 1);
    }

    @Test
    void searchWithoutAFilterIsWhatAllWasAndAccountsAreReadAsBefore() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Example Gym", "a", "N1"));
        deliver(business, booked(LocalDate.of(2026, 10, 2), -100, "Example Gym", "b", "N2"));

        assertThat(found(TransactionFilter.none())).containsExactly("b", "a");
        assertThat(transactions.all(0).items()).hasSize(2);
        assertThat(transactions.forAccount(everyday.id(), 0).items()).hasSize(1);
    }

    // ----- the bookkeeping category hint (issue #590)

    /** What the bookkeeping tool reports now: a delivery is the whole list (decision 117), so every expense is delivered with the earlier ones. */
    private final java.util.Map<String, DeliveredTransaction> reported = new java.util.LinkedHashMap<>();

    private void expense(Account bookkeeping, String reference, String description, String hintJson) {
        String raw = "{\"reference\":\"" + reference + "\"" + hintJson + "}";
        reported.put(reference, new DeliveredTransaction(LocalDate.of(2026, 10, 2), null, -4000, "EUR", "Corner Grocery", null, description,
                TransactionStatus.BOOKED, reference, raw));
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.copyOf(reported.values()), LocalDate.of(2026, 10, 1), Removal.GUARDED);
    }

    @Test
    void theHintFilterListsTheRowsWithThatWholeHintIgnoringAsciiCaseAndNoOtherRow() {
        Account bookkeeping = new AccountService(jdbc, CLOCK).ensureBookkeepingAccount();
        expense(bookkeeping, "H1", "hint-food", ",\"category_hint\":\"Groceries\"");
        expense(bookkeeping, "H2", "hint-pet-food", ",\"category_hint\":\"pet groceries\"");
        expense(bookkeeping, "H3", "no-hint", "");
        expense(bookkeeping, "H6", "spaced-hint", ",\"category_hint\":\" Spaced \"");
        expense(bookkeeping, "H4", "blank-hint", ",\"category_hint\":\"\"");
        deliver(everyday, booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "csv-row", "H5"));
        long csvRow = jdbc.sql("select id from transactions where reference = 'H5'").query(Long.class).single();
        jdbc.sql("update transactions set raw = '{\"category_hint\":\"groceries\"}' where id = ?").param(csvRow).update(); // only a bookkeeping row has a hint

        TransactionFilter byHint = TransactionFilter.none().withHint(" groceries ");

        assertThat(found(byHint)).containsExactly("hint-food");
        assertThat(found(TransactionFilter.none().withHint("PET GROCERIES"))).containsExactly("hint-pet-food");
        assertThat(found(TransactionFilter.none().withHint("grocer"))).isEmpty();
        assertThat(found(TransactionFilter.none().withHint("spaced"))).containsExactly("spaced-hint");
        assertThat(found(TransactionFilter.none().withHint("  "))).hasSize(6);
        assertThat(byHint.isEmpty()).isFalse();
        assertThat(transactions.totals(byHint).count()).isEqualTo(1);
        // The value is bound, never joined into the query.
        assertThat(found(TransactionFilter.none().withHint("x' or 1=1 --"))).isEmpty();
    }

    @Test
    void theHintOfARowIsReadFromItsRawAndOnlyForTheBookkeepingSourceAndOnlyWhenNotBlank() {
        Account bookkeeping = new AccountService(jdbc, CLOCK).ensureBookkeepingAccount();
        expense(bookkeeping, "G1", "with", ",\"category_hint\":\"Groceries\"");
        expense(bookkeeping, "G2", "without", "");
        expense(bookkeeping, "G3", "blank", ",\"category_hint\":\"  \"");
        deliver(everyday, booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "csv-row", "G4"));
        java.util.function.Function<String, Long> id = ref -> jdbc.sql("select id from transactions where reference = ?").param(ref).query(Long.class).single();

        assertThat(transactions.categoryHint(id.apply("G1"))).contains("Groceries");
        assertThat(transactions.categoryHint(id.apply("G2"))).isEmpty();
        assertThat(transactions.categoryHint(id.apply("G3"))).isEmpty();
        assertThat(transactions.categoryHint(id.apply("G4"))).isEmpty();
        assertThat(transactions.categoryHint(-5)).isEmpty();
    }

    // ----- the order (issue #397)

    private List<String> order(TransactionSort sort) {
        return transactions.search(TransactionFilter.none(), sort, 0).items().stream().map(Transaction::shownDescription).toList();
    }

    private static TransactionSort sort(TransactionSort.Column column, TransactionSort.Order order) {
        return new TransactionSort(column, order);
    }

    @Test
    void theDefaultSortIsTheOrderThePageAlwaysHad() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "a", "S1"),
                booked(LocalDate.of(2026, 10, 3), -200, "Example Energy", "b", "S2"),
                booked(LocalDate.of(2026, 10, 3), -300, "Example Telecom", "c", "S3"));

        assertThat(order(TransactionSort.DEFAULT)).containsExactly("c", "b", "a");
        assertThat(transactions.search(TransactionFilter.none(), 0).items()).isEqualTo(transactions.search(TransactionFilter.none(), TransactionSort.DEFAULT, 0).items());
    }

    @Test
    void amountSortsBySizeAndTiesGoNewestDateThenHighestId() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -10000, "Corner Grocery", "hundred", "A1"),
                booked(LocalDate.of(2026, 10, 2), 1234, "Example Client BV", "in", "A2"),
                booked(LocalDate.of(2026, 10, 3), -123456, "Example Energy", "big", "A3"),
                booked(LocalDate.of(2026, 10, 4), -1234, "Example Gym", "tie-new", "A4"),
                booked(LocalDate.of(2026, 10, 2), -1234, "Example Telecom", "tie-same-day-late", "A5"));

        assertThat(order(sort(TransactionSort.Column.AMOUNT, TransactionSort.Order.DESC)))
                .containsExactly("big", "hundred", "tie-new", "tie-same-day-late", "in");
        assertThat(order(sort(TransactionSort.Column.AMOUNT, TransactionSort.Order.ASC)))
                .containsExactly("tie-new", "tie-same-day-late", "in", "hundred", "big");
    }

    @Test
    void counterpartySortsWithoutCaseAndRowsWithoutOneComeLastBothWays() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Example Telecom", "t", "C1"),
                booked(LocalDate.of(2026, 10, 2), -100, null, "none", "C2"),
                booked(LocalDate.of(2026, 10, 3), -100, "corner grocery", "g", "C3"),
                booked(LocalDate.of(2026, 10, 4), -100, "Example Energy", "e", "C4"),
                booked(LocalDate.of(2026, 10, 5), -100, "", "empty", "C5"));

        assertThat(order(sort(TransactionSort.Column.COUNTERPARTY, TransactionSort.Order.ASC))).containsExactly("g", "e", "t", "empty", "none");
        assertThat(order(sort(TransactionSort.Column.COUNTERPARTY, TransactionSort.Order.DESC))).containsExactly("t", "e", "g", "empty", "none");
    }

    @Test
    void counterpartySortReadsTheCleanCounterpartyWhenTheRowIsDerivedAndTheDeliveredOneWhenNot() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "ZZZ RAW", "derived", "D1"),
                booked(LocalDate.of(2026, 10, 2), -100, "Beta Shop", "plain", "D2"));
        jdbc.sql("update transactions set clean_counterparty = 'Alpha Shop', clean_description = 'derived' where reference = 'D1'").update();

        assertThat(order(sort(TransactionSort.Column.COUNTERPARTY, TransactionSort.Order.ASC))).containsExactly("derived", "plain");
        jdbc.sql("update transactions set clean_description = null where reference = 'D1'").update();
        assertThat(order(sort(TransactionSort.Column.COUNTERPARTY, TransactionSort.Order.ASC))).containsExactly("plain", "derived");
    }

    @Test
    void accountSortsByTheAccountNameWithoutCaseAndTiesGoNewestFirst() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "e-old", "A1"),
                booked(LocalDate.of(2026, 10, 5), -100, "Corner Grocery", "e-new", "A2"));
        deliver(business, booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "c", "A3"));

        assertThat(order(sort(TransactionSort.Column.ACCOUNT, TransactionSort.Order.ASC))).containsExactly("c", "e-new", "e-old");
        assertThat(order(sort(TransactionSort.Column.ACCOUNT, TransactionSort.Order.DESC))).containsExactly("e-new", "e-old", "c");
    }

    @Test
    void descriptionSortsByTheShownDescriptionAndRowsWithoutOneComeLastBothWays() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "Zebra", "B1"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "", "B2"),
                booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "apple", "B3"),
                booked(LocalDate.of(2026, 10, 4), -100, "Corner Grocery", "raw text", "B4"));
        jdbc.sql("update transactions set clean_counterparty = 'Corner Grocery', clean_description = 'Mango' where reference = 'B4'").update();

        assertThat(order(sort(TransactionSort.Column.DESCRIPTION, TransactionSort.Order.ASC))).containsExactly("apple", "Mango", "Zebra", "");
        assertThat(order(sort(TransactionSort.Column.DESCRIPTION, TransactionSort.Order.DESC))).containsExactly("Zebra", "Mango", "apple", "");
    }

    @Test
    void categorySortsByTheNameShownNamedFirstThenSplitRowsThenTransfersAndRowsWithoutOneBothWays() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "by-rule", "K1"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "by-hand", "K2"),
                booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "none", "K3"),
                booked(LocalDate.of(2026, 10, 4), -100, "Corner Grocery", "split", "K4"),
                booked(LocalDate.of(2026, 10, 5), -100, "Corner Grocery", "no-category-by-hand", "K5"),
                booked(LocalDate.of(2026, 10, 6), -100, "Corner Grocery", "hand-over-rule", "K6"));
        long food = category("Zz Food");
        long fun = category("aa fun");
        jdbc.sql("update transactions set rule_category_id = ? where reference in ('K1', 'K5', 'K6')").param(food).update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) select id, ?, '2026-11-01T00:00:00Z' from transactions where reference in ('K2', 'K6')")
                .param(fun).update();
        jdbc.sql("insert into transaction_no_category (transaction_id, set_at) select id, '2026-11-01T00:00:00Z' from transactions where reference = 'K5'").update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) select id, -100, '2026-11-01T00:00:00Z' from transactions where reference = 'K4'").update();
        jdbc.sql("update transactions set rule_category_id = ? where reference = 'K4'").param(food).update(); // under a split the rule's category does not show

        // by-hand and hand-over-rule both show "aa fun" and tie, newest first; the rows that show no name keep newest first, a split row before them
        assertThat(order(sort(TransactionSort.Column.CATEGORY, TransactionSort.Order.ASC)))
                .containsExactly("hand-over-rule", "by-hand", "by-rule", "split", "no-category-by-hand", "none");
        assertThat(order(sort(TransactionSort.Column.CATEGORY, TransactionSort.Order.DESC)))
                .containsExactly("by-rule", "hand-over-rule", "by-hand", "split", "no-category-by-hand", "none");
    }

    @Test
    void aTransferHasNoCategoryNameInTheCategorySort() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "plain", "T1"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "transfer", "T2"));
        jdbc.sql("update transactions set rule_category_id = ? where reference in ('T1', 'T2')").param(category("Zz Food")).update();
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'T2'").update();

        assertThat(order(sort(TransactionSort.Column.CATEGORY, TransactionSort.Order.ASC))).containsExactly("plain", "transfer");
        assertThat(order(sort(TransactionSort.Column.CATEGORY, TransactionSort.Order.DESC))).containsExactly("plain", "transfer");
    }

    private long category(String name) {
        jdbc.sql("insert into category (name, archived, created_at) values (?, 0, '2026-11-01T00:00:00Z')").param(name).update(); // names no migration seeds
        return jdbc.sql("select id from category where name = ?").param(name).query(Long.class).single();
    }

    @Test
    void dateAscendingGivesTheOldestFirstAndTheLowestIdFirstOnTheSameDay() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "late", "E1"),
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "first-id", "E2"),
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "second-id", "E3"));

        assertThat(order(sort(TransactionSort.Column.DATE, TransactionSort.Order.ASC))).containsExactly("first-id", "second-id", "late");
        assertThat(order(sort(TransactionSort.Column.DATE, TransactionSort.Order.DESC))).containsExactly("late", "second-id", "first-id");
    }

    @Test
    void pagingInAnotherOrderHoldsEveryRowExactlyOnce() {
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i < TransactionService.PAGE_SIZE + 5; i++) {
            many.add(booked(LocalDate.of(2026, 1, 1).plusDays(i % 7), -(100 + i % 4), "Corner Grocery", "item " + i, "P" + i));
        }
        deliver(everyday, many.toArray(new DeliveredTransaction[0]));

        for (TransactionSort.Column column : TransactionSort.Column.values()) {
            TransactionSort sorted = sort(column, TransactionSort.Order.ASC);
            List<String> both = new ArrayList<>(transactions.search(TransactionFilter.none(), sorted, 0).items().stream().map(Transaction::shownDescription).toList());
            both.addAll(transactions.search(TransactionFilter.none(), sorted, 1).items().stream().map(Transaction::shownDescription).toList());
            assertThat(both).as(column.code()).hasSize(TransactionService.PAGE_SIZE + 5).doesNotHaveDuplicates();
        }
    }

    @Test
    void theDefaultSortStillSortsNothingButAnotherOneMayUseATemporaryTree() {
        TransactionFilter byAccount = new TransactionFilter(null, everyday.id(), null, LocalDate.of(2026, 10, 1), null, null, null, null);

        assertThat(String.join("; ", transactions.queryPlan(byAccount, TransactionSort.DEFAULT))).contains("transactions_by_account_date").doesNotContain("TEMP B-TREE");
        assertThat(String.join("; ", transactions.queryPlan(byAccount, sort(TransactionSort.Column.AMOUNT, TransactionSort.Order.DESC)))).isNotEmpty();
    }

    @Test
    void aPageOfAnotherOrderIsFastWithManyRows() {
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            many.add(booked(LocalDate.of(2020, 1, 1).plusDays(i % 2000), -(100 + i % 9000), "Shop " + i % 300, "item " + i, "F" + i));
        }
        deliver(everyday, many.toArray(new DeliveredTransaction[0]));

        for (TransactionSort.Column column : List.of(TransactionSort.Column.AMOUNT, TransactionSort.Column.COUNTERPARTY)) {
            long start = System.nanoTime();
            TransactionPage page = transactions.search(TransactionFilter.none(), sort(column, TransactionSort.Order.DESC), 0);
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertThat(page.items()).hasSize(TransactionService.PAGE_SIZE);
            assertThat(millis).as(column.code()).isLessThan(1000);
        }
    }

    @Test
    void parseReadsTheColumnAndOrderAndFallsBackWithoutAnError() {
        assertThat(TransactionSort.parse("amount", "asc")).isEqualTo(sort(TransactionSort.Column.AMOUNT, TransactionSort.Order.ASC));
        assertThat(TransactionSort.parse("counterparty", null)).isEqualTo(sort(TransactionSort.Column.COUNTERPARTY, TransactionSort.Order.ASC));
        assertThat(TransactionSort.parse("category", null)).isEqualTo(sort(TransactionSort.Column.CATEGORY, TransactionSort.Order.ASC));
        assertThat(TransactionSort.parse("account", "desc")).isEqualTo(sort(TransactionSort.Column.ACCOUNT, TransactionSort.Order.DESC));
        assertThat(TransactionSort.parse("description", null)).isEqualTo(sort(TransactionSort.Column.DESCRIPTION, TransactionSort.Order.ASC));
        assertThat(TransactionSort.parse("amount", "x")).isEqualTo(sort(TransactionSort.Column.AMOUNT, TransactionSort.Order.DESC));
        assertThat(TransactionSort.parse(null, null)).isEqualTo(TransactionSort.DEFAULT);
        assertThat(TransactionSort.parse("", "")).isEqualTo(TransactionSort.DEFAULT);
        assertThat(TransactionSort.parse("bogus", "asc")).isEqualTo(TransactionSort.DEFAULT);
        assertThat(TransactionSort.DEFAULT.isDefault()).isTrue();
        assertThat(TransactionSort.parse("amount", "asc").isDefault()).isFalse();
    }

    @Test
    void choosingTheCurrentColumnFlipsItAndAnotherColumnStartsAtItsFirstOrder() {
        assertThat(TransactionSort.DEFAULT.choose(TransactionSort.Column.DATE)).isEqualTo(sort(TransactionSort.Column.DATE, TransactionSort.Order.ASC));
        assertThat(TransactionSort.DEFAULT.choose(TransactionSort.Column.AMOUNT)).isEqualTo(sort(TransactionSort.Column.AMOUNT, TransactionSort.Order.DESC));
        assertThat(TransactionSort.DEFAULT.choose(TransactionSort.Column.COUNTERPARTY)).isEqualTo(sort(TransactionSort.Column.COUNTERPARTY, TransactionSort.Order.ASC));
    }

    // ----- the database does the work, with its indexes

    @Test
    void anAccountAndDateFilterAndAScopeFilterRunOnAnIndexWithoutSorting() {
        List<String> byAccount = transactions.queryPlan(new TransactionFilter("grocery", everyday.id(), null, LocalDate.of(2026, 10, 1),
                OCTOBER_END, null, null, null));
        List<String> byScope = transactions.queryPlan(new TransactionFilter(null, null, Scope.PRIVATE, null, null, null, null, null));
        List<String> byDate = transactions.queryPlan(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 1), null, null, null, null));

        assertThat(String.join("; ", byAccount)).contains("transactions_by_account_date").doesNotContain("TEMP B-TREE");
        assertThat(String.join("; ", byScope)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
        assertThat(String.join("; ", byDate)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
    }

    @Test
    void theExportBatchQueryRunsOnAnIndexWithoutSorting() {
        TransactionService.ExportCursor after = new TransactionService.ExportCursor(LocalDate.of(2026, 10, 20), 500L);
        List<String> byAccount = transactions.exportBatchPlan(new TransactionFilter(null, everyday.id(), null, LocalDate.of(2026, 10, 1),
                OCTOBER_END, null, null, null), after, 200);
        List<String> first = transactions.exportBatchPlan(TransactionFilter.none(), null, 200);

        assertThat(String.join("; ", byAccount)).contains("transactions_by_account_date").doesNotContain("TEMP B-TREE");
        assertThat(String.join("; ", first)).doesNotContain("TEMP B-TREE");
    }

    @Test
    void aCategoryFilterWithADateFilterStillRunsOnAnIndexWithoutSorting() {
        // Issue #88: the category is looked up per row by its primary key, so the date index still drives the page.
        List<String> byCategory = transactions.queryPlan(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 1), OCTOBER_END, null,
                null, null, 3L));
        List<String> none = transactions.queryPlan(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 1), null, null, null, null,
                TransactionFilter.NO_CATEGORY));

        assertThat(String.join("; ", byCategory)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
        assertThat(String.join("; ", none)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
    }

    // ----- a transaction split over categories (issue #99)

    private void split(long id, long cents, long... categoryAndAmount) {
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, ?, '2026-11-01T10:00:00Z')").params(id, cents).update();
        for (int i = 0; i < categoryAndAmount.length; i += 2) {
            jdbc.sql("insert into transaction_split_part (transaction_id, position, amount_cents, category_id) values (?, ?, ?, ?)")
                    .params(id, i / 2 + 1, categoryAndAmount[i + 1], categoryAndAmount[i]).update();
        }
    }

    private static TransactionFilter category(long id) {
        return new TransactionFilter(null, null, null, null, null, null, null, null, id);
    }

    @Test
    void aSplitRowMatchesTheCategoryFilterOfEachPartOnceAndTotalsAddOnlyThatPartAndNoCategoryNeverMatchesIt() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -10000, "Corner Grocery", "split", "X1"),
                booked(LocalDate.of(2026, 10, 2), -2000, "Example Gym", "plain", "X2"));
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, 1, '2026-11-01T10:00:00Z')").param(idOf("X1")).update();
        split(idOf("X1"), -10000, 2, -6000, 5, -3000, 6, -1000);
        jdbc.sql("update transactions set rule_category_id = 2, rules_checked = 1 where id = ?").param(idOf("X2")).update();

        // Category 1 is the hand choice under the split and does not count while the split exists.
        assertThat(found(category(1))).isEmpty();
        assertThat(found(category(2))).containsExactlyInAnyOrder("split", "plain");
        assertThat(transactions.totals(category(2)).outgoing()).isEqualTo(Money.eur(-8000));
        assertThat(transactions.totals(category(5)).outgoing()).isEqualTo(Money.eur(-3000));
        assertThat(transactions.totals(category(6)).count()).isEqualTo(1);
        assertThat(found(category(TransactionFilter.NO_CATEGORY))).isEmpty();
        assertThat(transactions.totals(TransactionFilter.none()).outgoing()).isEqualTo(Money.eur(-12000));
    }

    @Test
    void aSplitRowWithANoCategoryPartMatchesTheNoCategoryFilterAndTotalsAddOnlyThatPart() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -10000, "Corner Grocery", "split", "X1"),
                booked(LocalDate.of(2026, 10, 2), -2000, "Example Gym", "plain", "X2"),
                booked(LocalDate.of(2026, 10, 3), -700, "Example Energy", "uncategorised", "X3"),
                booked(LocalDate.of(2026, 10, 4), -500, "Example Telecom", "other split", "X4"));
        split(idOf("X1"), -10000, 2, -6000, 5, -3000);
        jdbc.sql("insert into split_no_category_part (transaction_id, position, amount_cents) values (?, 1, -1000)").param(idOf("X1")).update();
        jdbc.sql("update transactions set rule_category_id = 2, rules_checked = 1 where id = ?").param(idOf("X2")).update();
        split(idOf("X4"), -500, 2, -300, 5, -200);

        TransactionFilter none = category(TransactionFilter.NO_CATEGORY);

        assertThat(found(none)).containsExactlyInAnyOrder("split", "uncategorised");
        assertThat(transactions.totals(none).outgoing()).as("only the part without a category of the split row, and the whole plain row")
                .isEqualTo(Money.eur(-1700));
        assertThat(transactions.totals(none).count()).isEqualTo(2);
        assertThat(found(category(2))).containsExactlyInAnyOrder("split", "plain", "other split");
        assertThat(transactions.totals(category(2)).outgoing()).isEqualTo(Money.eur(-8300));
    }

    @Test
    void theCategoryAndDateFilterWithASplitInTheDatabaseStillRunsOnTheDateIndexWithoutSorting() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -10000, "Corner Grocery", "split", "X1"));
        split(idOf("X1"), -10000, 2, -6000, 5, -4000);

        List<String> plan = transactions.queryPlan(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 1), OCTOBER_END, null, null, null, 2L));

        assertThat(String.join("; ", plan)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
    }

    @Test
    void aSplitRowIsNotInTheReviewInboxOrItsCount() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -10000, "Corner Grocery", "split", "X1"),
                booked(LocalDate.of(2026, 10, 2), -2000, "Example Gym", "plain", "X2"));
        split(idOf("X1"), -10000, 2, -6000, 5, -4000);

        assertThat(transactions.reviewInbox(0).items()).extracting(Transaction::shownDescription).containsExactly("plain");
        assertThat(transactions.reviewInboxCount()).isEqualTo(1);
    }

    @Test
    void theTransfersFilterAndTheCategoryFiltersWithTheTransferConditionStillRunOnTheDateIndexWithoutSorting() {
        // Issue #96: a transfer condition on the row itself does not change how the page is read.
        List<String> transfersOnly = transactions.queryPlan(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 1), null, null, null,
                null, TransactionFilter.TRANSFERS));
        List<String> byCategory = transactions.queryPlan(new TransactionFilter(null, null, null, LocalDate.of(2026, 10, 1), OCTOBER_END, null,
                null, null, 3L));

        assertThat(String.join("; ", transfersOnly)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
        assertThat(String.join("; ", byCategory)).contains("transactions_by_date").doesNotContain("TEMP B-TREE");
    }

    // ----- transfers between own accounts (issue #96)

    @Test
    void aTransferIsCountedButIsNeitherIncomingNorOutgoingHasItsOwnFilterHasNoCategoryAndIsNotReservationSpending() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -5000, "Corner Grocery", "shop", "T1"),
                new DeliveredTransaction(LocalDate.of(2026, 10, 2), null, -10000, "EUR", "Company", "NL94XMPL0000000003", "to company",
                        TransactionStatus.BOOKED, "T2", "raw"));
        deliver(business, new DeliveredTransaction(LocalDate.of(2026, 10, 3), null, 10000, "EUR", "Sam Voorbeeld", null, "from private",
                TransactionStatus.BOOKED, "T3", "raw"));
        transfers.recognise();

        TransactionTotals totals = transactions.totals(TransactionFilter.none());

        assertThat(totals.count()).isEqualTo(3);
        assertThat(totals.transferCount()).isEqualTo(2);
        assertThat(totals.incoming()).isEqualTo(Money.eur(0));
        assertThat(totals.outgoing()).isEqualTo(Money.eur(-5000));
        assertThat(found(new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.TRANSFERS)))
                .containsExactlyInAnyOrder("to company", "from private");
        assertThat(found(new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.NO_CATEGORY)))
                .containsExactly("shop");
        assertThat(transactions.bookedSpending(Scope.PRIVATE, LocalDate.of(2026, 10, 1), OCTOBER_END, 10)).extracting(Transaction::shownDescription)
                .containsExactly("shop");
        assertThat(transactions.totals(new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.TRANSFERS))
                .incoming()).isEqualTo(Money.eur(0));
    }

    // ----- the booked spending of a scope, searched and paged (issue #54)

    @Test
    void bookedSpendingByAFilterListsTheSameRowsAsTheWindowedOneFoundByPhraseAndDaysNewestFirstFiftyToAPage() {
        for (int i = 0; i < 51; i++) {
            deliver(everyday, booked(LocalDate.of(2026, 9, 1).plusDays(i % 25), -(100 + i), "Corner Grocery", "row " + i, "P" + i));
        }
        deliver(everyday, booked(LocalDate.of(2026, 9, 2), 500, "Corner Grocery", "income", "I1"));
        deliver(business, booked(LocalDate.of(2026, 9, 2), -500, "Corner Grocery", "other scope", "B1"));
        deliver(everyday, booked(LocalDate.of(2026, 9, 2), -777, "Example Gym", "no match", "G1"));

        TransactionPage first = transactions.bookedSpending(Scope.PRIVATE, text("grocery"), 0);
        TransactionPage second = transactions.bookedSpending(Scope.PRIVATE, text("grocery"), 1);

        assertThat(first.items()).hasSize(50);
        assertThat(first.hasNext()).isTrue();
        assertThat(second.items()).hasSize(1);
        assertThat(second.hasNext()).isFalse();
        assertThat(first.items()).extracting(Transaction::bookingDate).isSortedAccordingTo(java.util.Comparator.reverseOrder());
        TransactionFilter days = new TransactionFilter(null, null, null, LocalDate.of(2026, 9, 2), LocalDate.of(2026, 9, 2), null, null, null);
        assertThat(transactions.bookedSpending(Scope.PRIVATE, days, 0).items()).extracting(Transaction::shownDescription)
                .containsExactlyInAnyOrder("row 1", "row 26", "no match");
        assertThat(transactions.bookedSpending(Scope.BUSINESS, days, 0).items()).extracting(Transaction::shownDescription)
                .containsExactly("other scope");
    }

    // ----- what the owner entered

    @Test
    void aNoteSurvivesADeliveryOfTheSameTransactionWithChangedSourceFields() {
        deliver(everyday, booked(LocalDate.of(2026, 10, 1), -1234, "Corner Grocery", "first text", "K1"));
        long id = transactions.forAccount(everyday.id(), 0).items().getFirst().id();
        transactions.setNote(id, "Birthday party");

        deliver(everyday, booked(LocalDate.of(2026, 10, 2), -1234, "Corner Grocery", "changed text", "K1"));

        Transaction after = transactions.get(id);
        assertThat(after.note()).isEqualTo("Birthday party");
        assertThat(after.shownDescription()).isEqualTo("changed text");
        assertThat(transactions.search(text("birthday"), 0).items()).isEmpty();
    }

    // ----- the review inbox (issue #92)

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    @Test
    void theReviewInboxHoldsExactlyTheBookedRowsWithoutAHandChoiceASkipMarkOrARuleCategoryNewestFirst() {
        deliver(everyday,
                booked(LocalDate.of(2026, 10, 1), -100, "Corner Grocery", "oldest", "I1"),
                booked(LocalDate.of(2026, 10, 3), -100, "Corner Grocery", "newest", "I2"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "hand", "I3"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "rule", "I4"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "skipped", "I5"),
                booked(LocalDate.of(2026, 10, 2), -100, "Corner Grocery", "middle", "I6"));
        deliver(business, booked(LocalDate.of(2026, 10, 2), 500, "Example Client BV", "other account", "I7"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 10, 3), null, -100, "EUR",
                "Corner Grocery", null, "pending", TransactionStatus.PENDING, null, "raw")));
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, 1, '2026-11-01T10:00:00Z')").param(idOf("I3")).update();
        jdbc.sql("update transactions set rule_category_id = 1, rules_checked = 1 where id = ?").param(idOf("I4")).update();
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, '2026-11-01T10:00:00Z')").param(idOf("I5")).update();

        TransactionPage inbox = transactions.reviewInbox(0);

        assertThat(inbox.items()).extracting(Transaction::shownDescription).containsExactly("newest", "other account", "middle", "oldest");
        assertThat(inbox.hasNext()).isFalse();
        assertThat(transactions.reviewInboxCount()).isEqualTo(4);
    }

    @Test
    void theReviewInboxPagesAtThePageSizeAndTheCountIsTheWholeInbox() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            rows.add(booked(LocalDate.of(2026, 9, 1).plusDays(i % 20), -100 - i, "Corner Grocery", "row " + i, "P" + i));
        }
        deliver(everyday, rows.toArray(DeliveredTransaction[]::new));

        TransactionPage first = transactions.reviewInbox(0);
        TransactionPage second = transactions.reviewInbox(1);

        assertThat(first.items()).hasSize(50);
        assertThat(first.hasNext()).isTrue();
        assertThat(second.items()).hasSize(1);
        assertThat(second.hasNext()).isFalse();
        assertThat(second.hasPrevious()).isTrue();
        assertThat(transactions.reviewInbox(-3).page()).isZero();
        assertThat(transactions.reviewInboxCount()).isEqualTo(51);
    }

    @Test
    void anEmptyReviewInboxHasNoRowsAndCountsZero() {
        assertThat(transactions.reviewInbox(0).items()).isEmpty();
        assertThat(transactions.reviewInboxCount()).isZero();
    }
}
