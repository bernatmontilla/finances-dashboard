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
