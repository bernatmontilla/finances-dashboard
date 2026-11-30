package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.TransferService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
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
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Categories, rules, a category set by hand and the passes that run the rules, on a real migrated SQLite file. Fictional data only. */
class CategoryServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    /** Counts the write transactions that begin and commit. */
    private static final class CountingManager extends DataSourceTransactionManager {
        int begun;
        int commits;

        CountingManager(SQLiteDataSource dataSource) {
            super(dataSource);
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begun++;
            super.doBegin(transaction, definition);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits++;
            super.doCommit(status);
        }
    }

    private JdbcClient jdbc;
    private CountingManager manager;
    private SQLiteDataSource dataSource;
    private TransactionService transactions;
    private CategoryService categories;
    private Account everyday;
    private Account company;
    private long groceries;
    private long energy;
    private long eatingOut;
    private long businessCosts;
    private long income;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new CountingManager(dataSource);
        AccountService accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        categories = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager),
                new TransferService(jdbc, CLOCK, manager), 500);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        groceries = id("Groceries");
        energy = id("Energy");
        eatingOut = id("Eating out");
        businessCosts = id("Business costs");
        income = id("Income");
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private static DeliveredTransaction booked(long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(DAY, null, cents, "EUR", counterparty, "NL10SHOP0000000101", description, TransactionStatus.BOOKED,
                reference, "raw");
    }

    private void deliver(Account account, DeliveredTransaction... batch) {
        transactions.deliver(account.id(), Source.CSV, List.of(batch));
    }

    private long txId(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private CategoryService.RuleInput byCounterparty(String text, long category) {
        return new CategoryService.RuleInput(text, null, null, null, null, null, category);
    }

    /** The category of a transaction as {@code name|how}. */
    private String shown(String reference) {
        Assignment a = categories.assignment(txId(reference));
        return (a.has() ? a.categoryName() : "-") + "|" + a.how();
    }

    private void fictionalSet() {
        deliver(everyday,
                booked(-1234, "Corner Grocery", "Weekly shop", "R1"),
                booked(-8000, "Example Energy", "Energy bill", "R2"),
                booked(-1500, "Example Gym", "Membership", "R3"));
        deliver(company, booked(250000, "Example Client BV", "Invoice 12", "R4"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.addRule(byCounterparty("example energy", energy));
        categories.addRule(new CategoryService.RuleInput("example client", null, null, company.id(), null, TransactionFilter.Direction.IN, income));
    }

    // ----- rules set the category of new transactions

    @Test
    void newTransactionsGetTheCategoryAndTheRuleOfTheFirstMatchAndASecondPassDoesNothing() {
        fictionalSet();

        assertThat(categories.categoriseNew()).isEqualTo(4);

        assertThat(shown("R1")).isEqualTo("Groceries|RULE");
        assertThat(shown("R2")).isEqualTo("Energy|RULE");
        assertThat(shown("R3")).isEqualTo("-|NONE");
        assertThat(shown("R4")).isEqualTo("Income|RULE");
        assertThat(categories.assignment(txId("R1")).ruleId()).isEqualTo(categories.rules().getFirst().id());
        assertThat(categories.categoriseNew()).isZero();
        deliver(everyday, booked(-1234, "Corner Grocery", "Weekly shop", "R1"));
        deliver(company, booked(250000, "Example Client BV", "Invoice 12", "R4"));
        assertThat(categories.categoriseNew()).isZero();
        assertThat(shown("R1")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aRuleOnABusinessAccountNeverSetsAPrivateOnlyCategory() {
        assertThatThrownBy(() -> categories.addRule(new CategoryService.RuleInput("x", null, null, company.id(), null, null, groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT);
                    assertThat(e.field()).isEqualTo("account");
                });
    }

    @Test
    void aRowWithoutCleanFieldsIsNotLookedAtYetAndOneWithOnlyDeliveredFieldsFallsBackToThem() {
        deliver(everyday, booked(-1234, "Corner Grocery", "Weekly shop", "R1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        jdbc.sql("update transactions set clean_version = null").update();
        assertThat(categories.categoriseNew()).isZero();

        jdbc.sql("update transactions set clean_version = 1, clean_counterparty = null, clean_description = null").update();
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("R1")).isEqualTo("Groceries|RULE");
    }

    // ----- changed rules reach existing rows only through the preview

    @Test
    void anAddedRuleDoesNotChangeCheckedRowsAndApplyingItChangesExactlyWhatThePreviewCounted() {
        fictionalSet();
        categories.categoriseNew();
        long gym = categories.addRule(byCounterparty("example gym", eatingOut)).id();

        assertThat(categories.categoriseNew()).isZero();
        assertThat(shown("R3")).isEqualTo("-|NONE");
        ApplyPreview preview = categories.preview();
        assertThat(preview.added()).isEqualTo(1);
        assertThat(preview.total()).isEqualTo(1);
        assertThat(preview.keptByHand()).isZero();
        assertThat(shown("R3")).isEqualTo("-|NONE");

        CategoryService.ApplyResult result = categories.apply(preview.fingerprint());

        assertThat(result.applied()).isTrue();
        assertThat(result.changed()).isEqualTo(1);
        assertThat(shown("R3")).isEqualTo("Eating out|RULE");
        assertThat(categories.assignment(txId("R3")).ruleId()).isEqualTo(gym);
        assertThat(categories.preview().total()).isZero();
    }

    @Test
    void thePreviewTellsAddedChangedRemovedAndOtherRuleApart() {
        fictionalSet();
        categories.categoriseNew();
        List<CategoryRule> rules = categories.rules();
        // R1 Groceries -> Eating out; R2 Energy -> none; R3 none -> Eating out via a new rule that comes first; R4 stays on its rule
        categories.updateRule(rules.get(0).id(), byCounterparty("corner grocery", eatingOut));
        categories.updateRule(rules.get(1).id(), byCounterparty("something else", energy));
        categories.addRule(byCounterparty("example gym", eatingOut));
        categories.addRule(new CategoryService.RuleInput("example client", null, null, null, null, null, income));
        categories.move(rules.get(2).id(), false);
        categories.move(rules.get(2).id(), false);

        ApplyPreview preview = categories.preview();

        assertThat(preview.changed()).isEqualTo(1);
        assertThat(preview.removed()).isEqualTo(1);
        assertThat(preview.added()).isEqualTo(1);
        assertThat(preview.otherRule()).isEqualTo(1);
        assertThat(preview.total()).isEqualTo(4);
        assertThat(categories.apply(preview.fingerprint()).changed()).isEqualTo(4);
        assertThat(shown("R1")).isEqualTo("Eating out|RULE");
        assertThat(shown("R2")).isEqualTo("-|NONE");
        assertThat(shown("R3")).isEqualTo("Eating out|RULE");
    }

    @Test
    void applyingAfterTheRulesChangedSincePreviewWritesNothing() {
        fictionalSet();
        categories.categoriseNew();
        categories.addRule(byCounterparty("example gym", eatingOut));
        ApplyPreview preview = categories.preview();
        categories.addRule(byCounterparty("example telecom", id("Telecom")));

        CategoryService.ApplyResult result = categories.apply(preview.fingerprint());

        assertThat(result.applied()).isFalse();
        assertThat(shown("R3")).isEqualTo("-|NONE");
        assertThat(categories.preview().fingerprint()).isNotEqualTo(preview.fingerprint());
    }

    @Test
    void applyingTwoThousandRowsWritesInBatchesOfAtMostFiveHundredEachInItsOwnTransaction() {
        List<DeliveredTransaction> batch = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            batch.add(booked(-100 - i, "Corner Grocery", "Shop " + i, "B" + i));
        }
        transactions.deliver(everyday.id(), Source.CSV, batch);
        categories.categoriseNew();
        categories.addRule(byCounterparty("corner grocery", groceries));
        ApplyPreview preview = categories.preview();
        assertThat(preview.added()).isEqualTo(2000);
        int before = manager.begun;
        int committedBefore = manager.commits;

        assertThat(categories.apply(preview.fingerprint()).changed()).isEqualTo(2000);

        assertThat(manager.begun - before).isEqualTo(4);
        assertThat(manager.commits - committedBefore).isEqualTo(4);
        assertThat(jdbc.sql("select count(*) from transactions where rule_category_id = ?").param(groceries).query(Long.class).single()).isEqualTo(2000);
    }

    @Test
    void theFirstPassOverManyRowsAlsoWritesInShortTransactions() {
        List<DeliveredTransaction> batch = new ArrayList<>();
        for (int i = 0; i < 1200; i++) {
            batch.add(booked(-100 - i, "Corner Grocery", "Shop " + i, "B" + i));
        }
        transactions.deliver(everyday.id(), Source.CSV, batch);
        categories.addRule(byCounterparty("corner grocery", groceries));
        int before = manager.begun;

        assertThat(categories.categoriseNew()).isEqualTo(1200);

        assertThat(manager.begun - before).isEqualTo(3);
    }

    // ----- what the owner chose by hand

    @Test
    void aCategorySetByHandSurvivesDeliveriesPassesAndApplyingTheRules() {
        fictionalSet();
        categories.categoriseNew();
        long r3 = txId("R3");
        long r1 = txId("R1");
        categories.setHand(r3, eatingOut);
        categories.setHand(r1, eatingOut);
        categories.addRule(byCounterparty("example gym", energy));

        deliver(everyday, booked(-1500, "Example Gym", "Membership changed text", "R3"), booked(-1234, "Corner Grocery", "Weekly shop", "R1"));
        categories.categoriseNew();
        ApplyPreview preview = categories.preview();
        categories.apply(preview.fingerprint());

        assertThat(preview.keptByHand()).isEqualTo(2);
        assertThat(shown("R3")).isEqualTo("Eating out|HAND");
        assertThat(shown("R1")).isEqualTo("Eating out|HAND");
        assertThat(categories.preview().keptByHand()).isEqualTo(2);
    }

    @Test
    void aCategorySetByHandIsLeftAloneByApplyEvenWhenSetBetweenThePreviewAndTheWrite() {
        fictionalSet();
        categories.categoriseNew();
        categories.addRule(byCounterparty("example gym", eatingOut));
        ApplyPreview preview = categories.preview();
        categories.setHand(txId("R3"), energy);

        categories.apply(preview.fingerprint());

        assertThat(shown("R3")).isEqualTo("Energy|HAND");
    }

    @Test
    void removingTheHandChoiceRunsTheRulesOnThatTransactionAtOnce() {
        fictionalSet();
        categories.categoriseNew();
        long r1 = txId("R1");
        categories.setHand(r1, eatingOut);
        categories.removeHand(r1);

        assertThat(shown("R1")).isEqualTo("Groceries|RULE");
        categories.setHand(txId("R3"), eatingOut);
        categories.removeHand(txId("R3"));
        assertThat(shown("R3")).isEqualTo("-|NONE");
    }

    @Test
    void aHandChoiceIsRefusedForAnArchivedCategoryTheOtherScopeAnUnknownCategoryAndAnUnknownTransaction() {
        fictionalSet();
        long archived = categories.add("Old", null).id();
        categories.archive(archived);

        assertThatThrownBy(() -> categories.setHand(txId("R1"), archived)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.ARCHIVED));
        assertThatThrownBy(() -> categories.setHand(txId("R1"), businessCosts)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT));
        assertThatThrownBy(() -> categories.setHand(txId("R1"), 99999)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY));
        assertThatThrownBy(() -> categories.setHand(99999, eatingOut)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
        assertThat(shown("R1")).isEqualTo("-|NONE");
    }

    @Test
    void aPendingBankRowWithAHandChoiceIsKeptWhenTheBankStopsReportingItAndOneWithOnlyARuleResultIsDeleted() {
        DeliveredTransaction hand = new DeliveredTransaction(DAY, null, -500, "EUR", "Corner Grocery", null, "pending one", TransactionStatus.PENDING,
                null, "raw");
        DeliveredTransaction rule = new DeliveredTransaction(DAY, null, -600, "EUR", "Corner Grocery", null, "pending two", TransactionStatus.PENDING,
                null, "raw");
        transactions.deliverFromBank(everyday.id(), List.of(hand, rule), null);
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        long handId = jdbc.sql("select id from transactions where description = 'pending one'").query(Long.class).single();
        categories.setHand(handId, eatingOut);

        var report = transactions.deliverFromBank(everyday.id(), List.of(), null);

        assertThat(report.pendingRemoved()).isEqualTo(1);
        assertThat(report.pendingKept()).isEqualTo(1);
        assertThat(transactions.get(handId).noLongerReported()).isTrue();
        assertThat(categories.assignment(handId).how()).isEqualTo(Assignment.How.HAND);
        assertThat(jdbc.sql("select count(*) from transactions where description = 'pending two'").query(Long.class).single()).isZero();
    }

    // ----- categories

    @Test
    void aCategoryCanBeAddedRenamedArchivedUnarchivedAndAnUnusedOneDeleted() {
        Category added = categories.add("  Pets ", Scope.PRIVATE);
        assertThat(added.name()).isEqualTo("Pets");
        assertThat(categories.rename(added.id(), "Pet care").name()).isEqualTo("Pet care");
        categories.archive(added.id());
        assertThat(categories.active()).extracting(Category::name).doesNotContain("Pet care");
        categories.unarchive(added.id());
        assertThat(categories.active()).extracting(Category::name).contains("Pet care");

        categories.delete(added.id());

        assertThat(categories.categories()).extracting(Category::name).doesNotContain("Pet care");
    }

    @Test
    void aNameThatIsTakenInAnyCaseBlankOrTooLongIsRefused() {
        assertThatThrownBy(() -> categories.add("GROCERIES", null)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NAME_TAKEN));
        assertThatThrownBy(() -> categories.rename(energy, "groceries")).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NAME_TAKEN));
        assertThatThrownBy(() -> categories.add("   ", null)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NAME_REQUIRED));
        assertThatThrownBy(() -> categories.add("x".repeat(61), null)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NAME_TOO_LONG));
        assertThat(categories.rename(groceries, "GROCERIES").name()).isEqualTo("GROCERIES");
        assertThat(categories.add("x".repeat(60), null).name()).hasSize(60);
    }

    @Test
    void archivingACategoryARuleSetsIsRefusedAndDeletingAUsedOneIsRefused() {
        fictionalSet();
        categories.categoriseNew();
        long hand = categories.add("By hand", null).id();
        categories.setHand(txId("R3"), hand);

        assertThatThrownBy(() -> categories.archive(groceries)).isInstanceOfSatisfying(CategoryException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.IN_USE);
            assertThat(e.count()).isEqualTo(1);
        });
        assertThatThrownBy(() -> categories.delete(groceries)).isInstanceOf(CategoryException.class);
        assertThatThrownBy(() -> categories.delete(hand)).isInstanceOf(CategoryException.class);
        categories.deleteRule(categories.rules().getFirst().id());
        // The rule is gone and its rows are uncategorised, so nothing uses the category any more.
        assertThat(categories.assignment(txId("R1")).has()).isFalse();
        categories.delete(groceries);
        assertThat(categories.categories()).extracting(Category::name).doesNotContain("Groceries");
    }

    @Test
    void mergingIntoACategoryOfAnotherScopeIsRefusedAndMergingMovesRulesHandChoicesAndRuleResults() {
        fictionalSet();
        categories.categoriseNew();
        long shop = categories.add("Shop", null).id();
        categories.setHand(txId("R3"), shop);
        long shopRule = categories.addRule(byCounterparty("example telecom", shop)).id();

        assertThatThrownBy(() -> categories.merge(eatingOut, groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT));
        assertThatThrownBy(() -> categories.merge(groceries, groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.SAME_CATEGORY));

        categories.merge(groceries, shop);

        assertThat(categories.categories()).extracting(Category::name).doesNotContain("Groceries");
        assertThat(shown("R1")).isEqualTo("Shop|RULE");
        assertThat(shown("R3")).isEqualTo("Shop|HAND");
        assertThat(categories.rules()).extracting(CategoryRule::categoryId).containsOnly(shop, energy, income);
        assertThat(categories.rule(shopRule).categoryId()).isEqualTo(shop);
        assertThat(categories.usage(shop).byHand()).isEqualTo(1);
    }

    // ----- rules

    @Test
    void aRuleWithAnInvalidIbanNoMatchFieldTooLongTextOrAnUnknownAccountIsRefusedNamingTheField() {
        assertThatThrownBy(() -> categories.addRule(new CategoryService.RuleInput(null, "NOT AN IBAN", null, null, null, null, groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.IBAN_INVALID);
                    assertThat(e.field()).isEqualTo("iban");
                });
        assertThatThrownBy(() -> categories.addRule(new CategoryService.RuleInput("  ", "", " ", null, null, null, groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NO_MATCH_FIELD));
        assertThatThrownBy(() -> categories.addRule(byCounterparty("x".repeat(101), groceries))).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.TEXT_TOO_LONG));
        assertThatThrownBy(() -> categories.addRule(new CategoryService.RuleInput("x", null, null, 99999L, null, null, groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_ACCOUNT));
        assertThatThrownBy(() -> categories.addRule(new CategoryService.RuleInput("x", null, null, null, Scope.BUSINESS, null, groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.field()).isEqualTo("scope"));
        assertThat(categories.rules()).isEmpty();
    }

    @Test
    void aRuleIsStoredCompactAndRulesCanBeMovedAndDeletedWhichLeavesTheirRowsUncategorised() {
        fictionalSet();
        categories.categoriseNew();
        CategoryRule iban = categories.addRule(new CategoryService.RuleInput(null, "nl10 shop 0000 0001 01", null, null, null, null, eatingOut));
        assertThat(iban.counterpartyIban()).isEqualTo("NL10SHOP0000000101");
        assertThat(iban.position()).isEqualTo(4);
        List<Long> order = categories.rules().stream().map(CategoryRule::id).toList();

        assertThat(categories.move(iban.id(), true)).isTrue();
        assertThat(categories.rules().stream().map(CategoryRule::id).toList())
                .containsExactly(order.get(0), order.get(1), iban.id(), order.get(2));
        assertThat(categories.move(order.get(0), true)).isFalse();
        assertThat(categories.move(order.get(2), false)).isFalse();

        long cleared = categories.deleteRule(order.get(0));
        assertThat(cleared).isEqualTo(1);
        assertThat(shown("R1")).isEqualTo("-|NONE");
        // The IBAN rule matches the delivered IBAN of every row: the grocery row (its own rule is gone) and the gym row would get it.
        assertThat(categories.preview().added()).isEqualTo(2);
    }

    // ----- the filter

    @Test
    void theCategoryFilterFindsWhatHasTheCategoryByHandOrByRuleAndNoneAndTotalsAgree() {
        fictionalSet();
        categories.categoriseNew();
        categories.setHand(txId("R3"), groceries);
        categories.setHand(txId("R2"), eatingOut);

        TransactionFilter filter = new TransactionFilter(null, null, null, null, null, null, null, null, groceries);
        assertThat(transactions.search(filter, 0).items()).extracting(t -> t.reference()).containsExactlyInAnyOrder("R1", "R3");
        assertThat(transactions.totals(filter).count()).isEqualTo(2);
        TransactionFilter none = new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.NO_CATEGORY);
        assertThat(transactions.search(none, 0).items()).isEmpty();
        categories.deleteRule(categories.rules().get(2).id());
        assertThat(transactions.search(none, 0).items()).extracting(t -> t.reference()).containsExactly("R4");
        assertThat(transactions.search(new TransactionFilter(null, null, null, null, null, null, null, null, 99999L), 0).items()).isEmpty();
    }

    // ----- hard rule 11

    @Test
    void noRuleTextIbanCategoryNameOrAmountIsWrittenToTheLog() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        root.addAppender(log);
        root.setLevel(Level.DEBUG);
        try {
            fictionalSet();
            categories.addRule(new CategoryService.RuleInput("secretcounterparty", "NL10SHOP0000000101", "secretwords", null, null, null, eatingOut));
            categories.categoriseNew();
            ApplyPreview preview = categories.preview();
            categories.apply(preview.fingerprint());
            categories.apply("stale");
            long own = categories.add("SecretCategoryName", null).id();
            categories.setHand(txId("R1"), own);
            categories.removeHand(txId("R1"));
            categories.merge(own, eatingOut);
            assertThatThrownBy(() -> categories.addRule(new CategoryService.RuleInput("x", "BAD IBAN", null, null, null, null, groceries)))
                    .isInstanceOf(CategoryException.class);
        } finally {
            root.detachAppender(log);
            root.setLevel(before);
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("secretcounterparty", "secretwords", "SecretCategoryName", "NL10SHOP0000000101", "Corner Grocery",
                "Example Energy", "12.34", "1234", "BAD IBAN");
    }

    // ----- transfers have no category (issue #96)

    @Test
    void aTransferBetweenOwnAccountsHasNoCategoryAndAChoiceMadeBeforeStaysAndShowsAgain() {
        deliver(everyday, booked(-1234, "Corner Grocery", "Weekly shop", "R1"));
        long id = txId("R1");
        categories.setHand(id, groceries);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(id).update();

        assertThatThrownBy(() -> categories.setHand(id, energy)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.TRANSFER));
        assertThat(jdbc.sql("select category_id from transaction_category where transaction_id = ?").param(id).query(Long.class).single())
                .isEqualTo(groceries);

        jdbc.sql("update transactions set is_transfer = 0 where id = ?").param(id).update();
        assertThat(shown("R1")).isEqualTo("Groceries|HAND");
        categories.setHand(id, energy);
        assertThat(shown("R1")).isEqualTo("Energy|HAND");
    }
}
