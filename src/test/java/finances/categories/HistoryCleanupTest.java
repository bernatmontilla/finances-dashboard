package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.CategoryException.Reason;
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

/** The history clean-up (issue #311): old uncategorised rows grouped by counterparty, one category for a group, leaving a group out. Fictional data only. */
class HistoryCleanupTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate START = LocalDate.of(2026, 10, 1);
    private static final LocalDate OLD = LocalDate.of(2026, 9, 10);

    private JdbcClient jdbc;
    private TransactionService transactions;
    private CategoryService categories;
    private Account everyday;
    private Account company;
    private long groceries;
    private long businessCosts;
    private long energy;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = ? where id = 1").param(START.toString()).update();
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        AccountService accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        categories = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), new TransferService(jdbc, CLOCK, manager), 500);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        groceries = id("Groceries");
        energy = id("Energy");
        businessCosts = id("Business costs");
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private static DeliveredTransaction booked(LocalDate day, long cents, String counterparty, String reference) {
        return new DeliveredTransaction(day, null, cents, "EUR", counterparty, "NL10SHOP0000000101", "Description", TransactionStatus.BOOKED, reference, "raw");
    }

    private void deliver(Account account, DeliveredTransaction... batch) {
        transactions.deliver(account.id(), Source.CSV, List.of(batch));
    }

    private long txId(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private String hand(String reference) {
        return jdbc.sql("select cast(category_id as text) from transaction_category where transaction_id = ?").param(txId(reference)).query(String.class)
                .optional().orElse("-");
    }

    private CategoryService.OlderGroup only(CategoryService.OlderSort sort) {
        List<CategoryService.OlderGroup> groups = categories.olderGroups(sort, 0).groups();
        assertThat(groups).hasSize(1);
        return groups.getFirst();
    }

    // ----- the grouping

    @Test
    void rowsOfOneCounterpartyAndScopeFormOneGroupWithCountSignedSumAndDates() {
        deliver(everyday,
                booked(LocalDate.of(2026, 9, 2), -1234, "Example Energy", "A1"),
                booked(LocalDate.of(2026, 7, 1), -1234, "example energy ", "A2"),
                booked(LocalDate.of(2026, 9, 28), -10000, " Example Energy", "A3"));

        CategoryService.OlderGroup group = only(CategoryService.OlderSort.COUNT);

        assertThat(group.count()).isEqualTo(3);
        assertThat(group.sumCents()).isEqualTo(-12468);
        assertThat(group.first()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(group.last()).isEqualTo(LocalDate.of(2026, 9, 28));
        assertThat(group.scope()).isEqualTo(Scope.PRIVATE);
        assertThat(group.key()).isEqualTo("example energy");
        assertThat(group.name()).isEqualTo("Example Energy");
        assertThat(group.newestId()).isEqualTo(txId("A3"));
    }

    @Test
    void theSameCounterpartyInTwoScopesGivesTwoGroups() {
        deliver(everyday, booked(OLD, -100, "Example Telecom", "P1"));
        deliver(company, booked(OLD, -200, "Example Telecom", "B1"));

        assertThat(categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups()).extracting(CategoryService.OlderGroup::scope)
                .containsExactlyInAnyOrder(Scope.PRIVATE, Scope.BUSINESS);
    }

    @Test
    void onlyOldUncategorisedBookedReportedRowsWithACounterpartyAreInAGroup() {
        deliver(everyday,
                booked(START, -100, "Example Gym", "ON"),
                booked(OLD, -100, "Example Gym", "PENDING"),
                booked(OLD, -100, "Example Gym", "TRANSFER"),
                booked(OLD, -100, "Example Gym", "GONE"),
                booked(OLD, -100, "", "NONAME"),
                booked(OLD, -100, "Example Gym", "HAND"),
                booked(OLD, -100, "Example Gym", "RULE"),
                booked(OLD, -100, "Example Gym", "SPLIT"),
                booked(OLD, -100, "Example Gym", "NOCAT"),
                booked(OLD, -100, "Example Gym", "SKIP"),
                booked(OLD, -100, "Example Gym", "OK"));
        jdbc.sql("update transactions set status = 'pending' where reference = 'PENDING'").update();
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'TRANSFER'").update();
        jdbc.sql("update transactions set no_longer_reported_at = '2026-11-01T00:00:00Z' where reference = 'GONE'").update();
        jdbc.sql("update transactions set rule_category_id = ? where reference = 'RULE'").param(groceries).update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, 'x')").params(txId("HAND"), groceries).update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -100, 'x')").param(txId("SPLIT")).update();
        jdbc.sql("insert into transaction_no_category (transaction_id, set_at) values (?, 'x')").param(txId("NOCAT")).update();
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, 'x')").param(txId("SKIP")).update();

        CategoryService.OlderGroup group = only(CategoryService.OlderSort.COUNT);

        assertThat(group.count()).isEqualTo(1);
        assertThat(group.newestId()).isEqualTo(txId("OK"));
        assertThat(categories.olderWithoutCounterparty()).isEqualTo(1);
    }

    @Test
    void theOlderCountOfTheInboxAndTheGroupsReadTheSameWhere() {
        deliver(everyday, booked(OLD, -100, "Example Gym", "O1"), booked(OLD, -100, "Example Gym", "O2"), booked(START, -100, "Example Gym", "N1"));

        assertThat(transactions.olderUncategorisedCount()).isEqualTo(2);
        assertThat(only(CategoryService.OlderSort.COUNT).count()).isEqualTo(2);
    }

    @Test
    void theInboxOlderRowsLineEqualsTheRowsTheCleanupListsAlsoWithATransferASkippedRowAndAHandCategory() {
        deliver(everyday,
                booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -100, "Corner Grocery", "G2"), booked(OLD, -100, "Example Energy", "E1"),
                booked(OLD, -100, "", "NONAME"), booked(OLD, -100, "Example Gym", "TRANSFER"), booked(OLD, -100, "Example Gym", "SKIP"),
                booked(OLD, -100, "Example Gym", "HAND"));
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'TRANSFER'").update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, 'x')").params(txId("HAND"), groceries).update();
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, 'x')").param(txId("SKIP")).update();

        long listed = categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups().stream().mapToLong(CategoryService.OlderGroup::count).sum()
                + categories.olderWithoutCounterparty();

        assertThat(listed).isEqualTo(4);
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(listed);
    }

    @Test
    void sortByCountAndByAmountOrderTheGroupsAndTiesAreBrokenTheSameWayEveryTime() {
        deliver(everyday,
                booked(OLD, -100, "Example Gym", "G1"), booked(OLD, -100, "Example Gym", "G2"), booked(OLD, -100, "Example Gym", "G3"),
                booked(OLD, -50000, "Example Landlord", "L1"),
                booked(OLD, -300, "Corner Grocery", "C1"), booked(OLD, -300, "Corner Grocery", "C2"), booked(OLD, -300, "Corner Grocery", "C3"));

        assertThat(categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups()).extracting(CategoryService.OlderGroup::key)
                .containsExactly("corner grocery", "example gym", "example landlord");
        assertThat(categories.olderGroups(CategoryService.OlderSort.AMOUNT, 0).groups()).extracting(CategoryService.OlderGroup::key)
                .containsExactly("example landlord", "corner grocery", "example gym");
        assertThat(CategoryService.OlderSort.parse("nonsense")).isEqualTo(CategoryService.OlderSort.COUNT);
        assertThat(CategoryService.OlderSort.parse("amount")).isEqualTo(CategoryService.OlderSort.AMOUNT);
    }

    @Test
    void fiftyOneGroupsMakeTwoPages() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            rows.add(booked(OLD, -100, "Counterparty " + String.format("%03d", i), "K" + i));
        }
        transactions.deliver(everyday.id(), Source.CSV, rows);

        CategoryService.OlderGroups first = categories.olderGroups(CategoryService.OlderSort.COUNT, 0);
        CategoryService.OlderGroups second = categories.olderGroups(CategoryService.OlderSort.COUNT, 1);

        assertThat(first.groups()).hasSize(50);
        assertThat(first.more()).isTrue();
        assertThat(second.groups()).hasSize(1);
        assertThat(second.more()).isFalse();
        assertThat(second.groups().getFirst().key()).isEqualTo("counterparty 050");
    }

    @Test
    void twentyThousandRowsOverFiveHundredCounterpartiesGroupInOneFastQuery() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            rows.add(booked(OLD.minusDays(i % 300), -100 - i, "Counterparty " + (i % 500), "P" + i));
        }
        transactions.deliver(everyday.id(), Source.CSV, rows);

        long begun = System.nanoTime();
        CategoryService.OlderGroups page = categories.olderGroups(CategoryService.OlderSort.COUNT, 0);
        long millis = (System.nanoTime() - begun) / 1_000_000;

        assertThat(page.groups()).hasSize(50);
        assertThat(page.more()).isTrue();
        assertThat(page.groups().getFirst().count()).isEqualTo(40);
        assertThat(millis).as("one grouped query, not one query per group").isLessThan(1000);
    }

    // ----- setting a category on a group

    @Test
    void aCategoryOnAGroupIsSetByHandOnEveryListedRowAndTheGroupLeavesTheList() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -200, "corner grocery", "G2"), booked(OLD, -300, "Example Gym", "X1"));

        CategoryService.OlderSet set = categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", groceries);

        assertThat(set.count()).isEqualTo(2);
        assertThat(set.newestId()).isEqualTo(txId("G2"));
        assertThat(hand("G1")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("G2")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("X1")).isEqualTo("-");
        assertThat(categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups()).extracting(CategoryService.OlderGroup::key).containsExactly("example gym");
        assertThat(categories.offer(set.newestId())).isPresent();
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).as("no rule is made").isZero();
    }

    @Test
    void rowsThatAreAlreadyDealtWithKeepExactlyWhatTheyHad() {
        deliver(everyday,
                booked(OLD, -100, "Corner Grocery", "TODO"),
                booked(OLD, -100, "Corner Grocery", "HAND"),
                booked(OLD, -100, "Corner Grocery", "RULE"),
                booked(OLD, -100, "Corner Grocery", "SPLIT"),
                booked(OLD, -100, "Corner Grocery", "NOCAT"),
                booked(OLD, -100, "Corner Grocery", "SKIP"),
                booked(START, -100, "Corner Grocery", "NEW"),
                booked(OLD, -100, "Corner Grocery", "TRANSFER"));
        jdbc.sql("update transactions set rule_category_id = ? where reference = 'RULE'").param(energy).update();
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'TRANSFER'").update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, 'x')").params(txId("HAND"), energy).update();
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -100, 'x')").param(txId("SPLIT")).update();
        jdbc.sql("insert into transaction_no_category (transaction_id, set_at) values (?, 'x')").param(txId("NOCAT")).update();
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, 'x')").param(txId("SKIP")).update();

        CategoryService.OlderSet set = categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", groceries);

        assertThat(set.count()).isEqualTo(1);
        assertThat(hand("TODO")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("HAND")).as("a category set by hand is never overwritten").isEqualTo(String.valueOf(energy));
        for (String untouched : List.of("RULE", "SPLIT", "NOCAT", "SKIP", "NEW", "TRANSFER")) {
            assertThat(hand(untouched)).as(untouched).isEqualTo("-");
        }
        assertThat(jdbc.sql("select rule_category_id from transactions where reference = 'RULE'").query(Long.class).single()).isEqualTo(energy);
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anUnknownArchivedOrWrongScopeCategoryStoresNothing() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"));
        long gone = categories.add("Old habit", null).id();
        categories.archive(gone);

        assertThatThrownBy(() -> categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", 999_999)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY));
        assertThatThrownBy(() -> categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", gone)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.ARCHIVED));
        assertThatThrownBy(() -> categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", businessCosts)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT));
        assertThatThrownBy(() -> categories.setHandForOlderGroup(Scope.PRIVATE, "  ", groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void aGroupAlreadyDealtWithSetsNothing() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"));
        categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", groceries);

        CategoryService.OlderSet again = categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", energy);

        assertThat(again).isEqualTo(new CategoryService.OlderSet(0, 0));
        assertThat(hand("G1")).isEqualTo(String.valueOf(groceries));
    }

    @Test
    void theRuleOfferedAfterAGroupCatchesTheRemainingRowsOldAndNew() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(START, -100, "Corner Grocery", "NEW"));
        CategoryService.OlderSet set = categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", groceries);
        RuleOffer offer = categories.offer(set.newestId()).orElseThrow();

        CategoryService.RuleInput input = new CategoryService.RuleInput(offer.counterparty(), offer.iban(), null, null, null, offer.direction(), groceries);
        long caught = categories.rememberRule(input, set.newestId());

        assertThat(caught).isEqualTo(1);
        assertThat(jdbc.sql("select rule_category_id from transactions where reference = 'NEW'").query(Long.class).single()).isEqualTo(groceries);
    }

    // ----- leaving a group uncategorised

    @Test
    void leavingAGroupMarksExactlyItsRowsAndTheyLeaveTheListAndTheOlderCount() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -100, "Corner Grocery", "G2"), booked(OLD, -100, "Example Gym", "X1"),
                booked(START, -100, "Corner Grocery", "NEW"));
        long before = transactions.olderUncategorisedCount();

        int left = categories.leaveOlderGroup(Scope.PRIVATE, "corner grocery");

        assertThat(left).isEqualTo(2);
        assertThat(categories.skipped(txId("G1"))).isTrue();
        assertThat(categories.skipped(txId("G2"))).isTrue();
        assertThat(categories.skipped(txId("X1"))).isFalse();
        assertThat(categories.skipped(txId("NEW"))).isFalse();
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(before - 2);
        assertThat(categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups()).extracting(CategoryService.OlderGroup::key).containsExactly("example gym");
        assertThat(categories.leaveOlderGroup(Scope.PRIVATE, "corner grocery")).isZero();
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    // ----- progress

    @Test
    void theProgressCountsCategorisedRowsAndThoseLeftOut() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            rows.add(booked(OLD, -100, "Counterparty " + i, "R" + i));
        }
        rows.add(booked(START, -100, "Counterparty 1", "NEW"));
        transactions.deliver(everyday.id(), Source.CSV, rows);
        categories.setHandForOlderGroup(Scope.PRIVATE, "counterparty 1", groceries);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -100, 'x')").param(txId("R2")).update();
        jdbc.sql("update transactions set rule_category_id = ? where reference = 'R3'").param(energy).update();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, 'x')").params(txId("R4"), energy).update();
        categories.leaveOlderGroup(Scope.PRIVATE, "counterparty 5");

        assertThat(categories.olderProgress()).isEqualTo(new CategoryService.OlderProgress(10, 4, 1));
    }

    @Test
    void noOldRowsGiveAnEmptyProgress() {
        deliver(everyday, booked(START, -100, "Example Gym", "NEW"));

        assertThat(categories.olderProgress()).isEqualTo(new CategoryService.OlderProgress(0, 0, 0));
        assertThat(categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups()).isEmpty();
    }

    // ----- hard rule 11

    @Test
    void theLogHoldsCountsOnly() {
        deliver(everyday, booked(OLD, -1234, "Secret Counterparty", "S1"), booked(OLD, -1234, "Other Secret", "S2"));
        LogCapture log = LogCapture.open();
        try (log) {
            categories.olderGroups(CategoryService.OlderSort.COUNT, 0);
            categories.olderProgress();
            categories.setHandForOlderGroup(Scope.PRIVATE, "secret counterparty", groceries);
            categories.leaveOlderGroup(Scope.PRIVATE, "other secret");
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).isNotEmpty().doesNotContainIgnoringCase("secret").doesNotContain("12.34", "1234", "NL10SHOP0000000101");
    }

    // ----- several groups and ticked rows (issue #418)

    @Test
    void severalGroupsGetOneHandChoiceOnEveryOldRowWithoutARuleAndTheKeyIsTheListsKey() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "A1"), booked(OLD, -200, " corner  grocery".replace("  ", " "), "A2"),
                booked(OLD, -300, "Example Gym", "B1"), booked(OLD, -400, "Example Energy", "C1"), booked(START, -500, "Corner Grocery", "NEW"));
        deliver(company, booked(OLD, -600, "Example Client BV", "D1"));
        long both = categories.add("Both scopes", null).id();
        long rules = categories.rules().size();

        int set = categories.setHandForOlderGroups(List.of(new CategoryService.OlderRef(Scope.PRIVATE, "corner grocery"),
                new CategoryService.OlderRef(Scope.PRIVATE, "example gym"), new CategoryService.OlderRef(Scope.BUSINESS, "example client bv")), both);

        assertThat(set).isEqualTo(4);
        assertThat(hand("A1")).isEqualTo(String.valueOf(both));
        assertThat(hand("A2")).isEqualTo(String.valueOf(both));
        assertThat(hand("D1")).isEqualTo(String.valueOf(both));
        assertThat(hand("C1")).isEqualTo("-");
        assertThat(hand("NEW")).isEqualTo("-");
        assertThat(categories.rules()).hasSize((int) rules);
        assertThat(categories.setHandForOlderGroups(List.of(new CategoryService.OlderRef(Scope.PRIVATE, "corner grocery"),
                new CategoryService.OlderRef(Scope.PRIVATE, "example energy")), both)).isEqualTo(1);
    }

    @Test
    void severalGroupsAreRefusedWithNothingStoredForACategoryThatFitsNotEveryScopeNoGroupTooManyAndABlankKey() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "A1"));
        deliver(company, booked(OLD, -600, "Example Client BV", "D1"));
        CategoryService.OlderRef privateGroup = new CategoryService.OlderRef(Scope.PRIVATE, "corner grocery");
        CategoryService.OlderRef businessGroup = new CategoryService.OlderRef(Scope.BUSINESS, "example client bv");
        long archived = categories.add("Old", null).id();
        categories.archive(archived);
        List<CategoryService.OlderRef> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(new CategoryService.OlderRef(Scope.PRIVATE, "group " + i));
        }
        java.util.Map<CategoryException.Reason, java.util.function.Supplier<Object>> cases = new java.util.LinkedHashMap<>();
        cases.put(CategoryException.Reason.SCOPE_CONFLICT, () -> categories.setHandForOlderGroups(List.of(privateGroup, businessGroup), groceries));
        cases.put(CategoryException.Reason.NOTHING_CHOSEN, () -> categories.setHandForOlderGroups(List.of(), groceries));
        cases.put(CategoryException.Reason.TOO_MANY_CHOSEN, () -> categories.setHandForOlderGroups(tooMany, groceries));
        cases.put(CategoryException.Reason.NOT_FOUND, () -> categories.setHandForOlderGroups(List.of(privateGroup, new CategoryService.OlderRef(Scope.PRIVATE, " ")), groceries));
        cases.put(CategoryException.Reason.UNKNOWN_CATEGORY, () -> categories.setHandForOlderGroups(List.of(privateGroup), 999_999));
        cases.put(CategoryException.Reason.ARCHIVED, () -> categories.setHandForOlderGroups(List.of(privateGroup), archived));
        cases.forEach((reason, call) -> assertThatThrownBy(call::get).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(reason)));
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void theRowsOfAGroupAreFoundByAnyRowNewestFirstAndOnlyTheOldUncategorisedOnesAreListed() {
        deliver(everyday, booked(LocalDate.of(2026, 8, 1), -100, "Corner Grocery", "A1"), booked(OLD, -200, "corner grocery", "A2"),
                booked(START, -300, "Corner Grocery", "NEW"), booked(OLD, -400, "Corner Grocery", "HAND"), booked(OLD, -500, "Example Gym", "B1"),
                new DeliveredTransaction(OLD, null, -600, "EUR", null, null, "no name", TransactionStatus.BOOKED, "NONAME", "raw"));
        categories.setHand(txId("HAND"), groceries);

        CategoryService.OlderRows rows = categories.olderGroupRows(txId("A1")).orElseThrow();

        assertThat(rows.ids()).containsExactly(txId("A2"), txId("A1"));
        assertThat(rows.more()).isFalse();
        assertThat(rows.scope()).isEqualTo(Scope.PRIVATE);
        assertThat(rows.name()).isEqualTo("Corner Grocery");
        assertThat(categories.olderGroupRows(99999)).isEmpty();
        assertThat(categories.olderGroupRows(txId("NONAME"))).isEmpty();
    }

    @Test
    void tickedOldRowsGetTheCategoryAndTheIdsCanOnlyNarrowTheGroupNeverWidenIt() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "A1"), booked(OLD, -200, "Corner Grocery", "A2"), booked(OLD, -300, "Corner Grocery", "A3"),
                booked(OLD, -400, "Corner Grocery", "HAND"), booked(START, -500, "Corner Grocery", "NEW"), booked(OLD, -600, "Example Gym", "OTHER"),
                booked(OLD, -700, "Corner Grocery", "TRANSFER"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("TRANSFER")).update();
        categories.setHand(txId("HAND"), energy);

        int set = categories.setHandForOlderRows(txId("A1"), List.of(txId("A1"), txId("A3"), txId("HAND"), txId("NEW"), txId("OTHER"), txId("TRANSFER"), 99999L),
                groceries);

        assertThat(set).isEqualTo(2);
        assertThat(hand("A1")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("A3")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("A2")).isEqualTo("-");
        assertThat(hand("HAND")).isEqualTo(String.valueOf(energy));
        assertThat(hand("NEW")).isEqualTo("-");
        assertThat(hand("OTHER")).isEqualTo("-");
        assertThat(hand("TRANSFER")).isEqualTo("-");
        assertThat(categories.setHandForOlderRows(txId("A1"), List.of(txId("A1"), txId("A3")), groceries)).isZero();
    }

    @Test
    void tickedOldRowsAreRefusedForAWrongCategoryNoIdsTooManyIdsAndAnUnknownGroup() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "A1"));
        long source = txId("A1");
        List<Long> tooMany = new java.util.ArrayList<>();
        for (long i = 1; i <= 51; i++) {
            tooMany.add(i);
        }
        assertThatThrownBy(() -> categories.setHandForOlderRows(source, List.of(source), businessCosts)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.SCOPE_CONFLICT));
        assertThatThrownBy(() -> categories.setHandForOlderRows(source, List.of(), groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.NOTHING_CHOSEN));
        assertThatThrownBy(() -> categories.setHandForOlderRows(source, tooMany, groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.TOO_MANY_CHOSEN));
        assertThatThrownBy(() -> categories.setHandForOlderRows(99999, List.of(source), groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.NOT_FOUND));
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    // ----- undo of a whole group write (issue #419)

    private static final Instant FIRST = Instant.parse("2026-11-15T09:00:00Z");
    private static final Instant SECOND = Instant.parse("2026-11-15T09:05:00Z");

    @Test
    void undoingASetRemovesExactlyTheHandChoicesOfThatWrite() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -100, "Corner Grocery", "G2"), booked(OLD, -100, "Example Gym", "X1"),
                booked(OLD, -100, "Example Energy", "E1"));
        categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", groceries, FIRST);
        categories.setHandForOlderGroup(Scope.PRIVATE, "example gym", groceries, SECOND);
        categories.setHand(txId("E1"), groceries);

        int removed = categories.undoOlderSet(FIRST, groceries);

        assertThat(removed).isEqualTo(2);
        assertThat(hand("G1")).isEqualTo("-");
        assertThat(hand("G2")).isEqualTo("-");
        assertThat(hand("X1")).as("another write with the same category stays").isEqualTo(String.valueOf(groceries));
        assertThat(hand("E1")).as("a hand choice from a row's own page stays").isEqualTo(String.valueOf(groceries));
        assertThat(categories.olderGroups(CategoryService.OlderSort.COUNT, 0).groups()).extracting(CategoryService.OlderGroup::key).contains("corner grocery");
        assertThat(categories.undoOlderSet(FIRST, groceries)).as("a second undo has nothing left to do").isZero();
    }

    @Test
    void undoingASetLeavesAloneEveryRowTheOwnerChangedSince() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "KEEP"), booked(OLD, -100, "Corner Grocery", "OTHERCAT"), booked(OLD, -100, "Corner Grocery", "AGAIN"),
                booked(OLD, -100, "Corner Grocery", "SPLIT"), booked(OLD, -100, "Corner Grocery", "TRANSFER"), booked(OLD, -100, "Corner Grocery", "NONE"),
                booked(OLD, -100, "Corner Grocery", "UNDO"));
        categories.setHandForOlderGroup(Scope.PRIVATE, "corner grocery", groceries, FIRST);
        categories.setHand(txId("OTHERCAT"), energy);
        categories.setHand(txId("AGAIN"), groceries);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -100, ?)").params(txId("SPLIT"), FIRST.toString()).update();
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'TRANSFER'").update();
        categories.setNone(txId("NONE"));

        // Only KEEP-like rows still hold the write's time with its category: UNDO and KEEP (the split and transfer rows keep theirs but are left alone).
        int removed = categories.undoOlderSet(FIRST, groceries);

        assertThat(removed).isEqualTo(2);
        assertThat(hand("KEEP")).isEqualTo("-");
        assertThat(hand("UNDO")).isEqualTo("-");
        assertThat(hand("OTHERCAT")).isEqualTo(String.valueOf(energy));
        assertThat(hand("AGAIN")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("SPLIT")).isEqualTo(String.valueOf(groceries));
        assertThat(hand("TRANSFER")).isEqualTo(String.valueOf(groceries));
        assertThat(jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transaction_split").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theSeveralGroupsWriteIsOneWriteAndOneUndoRemovesItAll() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -100, "Example Gym", "X1"), booked(OLD, -100, "Example Energy", "E1"));
        int set = categories.setHandForOlderGroups(List.of(new CategoryService.OlderRef(Scope.PRIVATE, "corner grocery"),
                new CategoryService.OlderRef(Scope.PRIVATE, "example gym")), groceries, FIRST);

        assertThat(set).isEqualTo(2);
        assertThat(categories.undoOlderSet(FIRST, groceries)).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    @Test
    void undoingTickedRowsAndTheOtherCategoryOfTheSameTimeLeavesTheOtherCategoryAlone() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "A1"), booked(OLD, -100, "Corner Grocery", "A2"));
        categories.setHandForOlderRows(txId("A1"), List.of(txId("A1")), groceries, FIRST);
        categories.setHandForOlderRows(txId("A2"), List.of(txId("A2")), energy, FIRST);

        assertThat(categories.undoOlderSet(FIRST, groceries)).isEqualTo(1);
        assertThat(hand("A1")).isEqualTo("-");
        assertThat(hand("A2")).isEqualTo(String.valueOf(energy));
    }

    @Test
    void undoingALeaveRemovesExactlyThatWritesMarksAndTheRowsAreOldUncategorisedAgain() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -100, "Corner Grocery", "G2"), booked(OLD, -100, "Example Gym", "X1"),
                booked(OLD, -100, "Example Energy", "E1"));
        categories.leaveOlderGroup(Scope.PRIVATE, "corner grocery", FIRST);
        categories.leaveOlderGroup(Scope.PRIVATE, "example gym", SECOND);
        categories.setHand(txId("G2"), groceries);
        long before = transactions.olderUncategorisedCount();

        int removed = categories.undoOlderLeave(FIRST);

        assertThat(removed).as("G2 got a category and lost its mark already").isEqualTo(1);
        assertThat(categories.skipped(txId("G1"))).isFalse();
        assertThat(categories.skipped(txId("X1"))).as("another write stays").isTrue();
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(before + 1);
        assertThat(hand("G2")).isEqualTo(String.valueOf(groceries));
        assertThat(categories.undoOlderLeave(FIRST)).isZero();
    }

    @Test
    void undoingALeaveLeavesAloneARowSplitOrMadeATransferSince() {
        deliver(everyday, booked(OLD, -100, "Corner Grocery", "G1"), booked(OLD, -100, "Corner Grocery", "SPLIT"), booked(OLD, -100, "Corner Grocery", "TRANSFER"));
        categories.leaveOlderGroup(Scope.PRIVATE, "corner grocery", FIRST);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -100, ?)").params(txId("SPLIT"), FIRST.toString()).update();
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'TRANSFER'").update();

        assertThat(categories.undoOlderLeave(FIRST)).isEqualTo(1);
        assertThat(categories.skipped(txId("G1"))).isFalse();
        assertThat(categories.skipped(txId("SPLIT"))).isTrue();
        assertThat(categories.skipped(txId("TRANSFER"))).isTrue();
    }

    @Test
    void theWritesWithoutATimeUseTheClockAndAnUndoLogsNoNameOrAmount() {
        deliver(everyday, booked(OLD, -100, "Secret Shop", "S1"));
        categories.setHandForOlderGroup(Scope.PRIVATE, "secret shop", groceries);

        assertThat(jdbc.sql("select set_at from transaction_category").query(String.class).single()).isEqualTo(CLOCK.instant().toString());
        assertThat(categories.writeTime()).isEqualTo(CLOCK.instant());
        assertThat(categories.undoOlderSet(CLOCK.instant(), groceries)).isEqualTo(1);
    }
}
