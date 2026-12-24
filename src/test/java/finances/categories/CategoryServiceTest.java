package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.TransferService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.OwnIbanService;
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
import java.util.Map;
import java.util.Set;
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
        /** When set, runs just before the write transaction with this number begins (counted from zero over the manager's life). */
        int fireAt = -1;
        Runnable beforeBegin;

        CountingManager(SQLiteDataSource dataSource) {
            super(dataSource);
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begun++;
            if (begun == fireAt && beforeBegin != null) {
                beforeBegin.run();
            }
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
    private AccountService accounts;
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
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        manager = new CountingManager(dataSource);
        accounts = new AccountService(jdbc, CLOCK);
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
    void archivingIgnoresARuleThatCanNeverMatchItsAccountAndStillCountsTheOthers() {
        long gym = categories.add("Gym", Scope.PRIVATE).id();
        long dead = categories.addRule(new CategoryService.RuleInput("example gym", null, null, everyday.id(), null, null, gym)).id();
        jdbc.sql("update account set scope = 'business' where id = ?").param(everyday.id()).update();
        categories.addRule(byCounterparty("example gym club", gym)); // no account limit: it can still match
        assertThatThrownBy(() -> categories.archive(gym)).isInstanceOfSatisfying(CategoryException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.IN_USE);
            assertThat(e.count()).isEqualTo(1);
        });
        categories.deleteRule(categories.rules().stream().filter(r -> r.id() != dead).findFirst().orElseThrow().id());

        categories.archive(gym);

        assertThat(categories.category(gym).archived()).isTrue();
        assertThat(categories.rules()).extracting(CategoryRule::id).containsExactly(dead);
        assertThat(categories.usage(gym).rules()).isEqualTo(1);
        assertThatThrownBy(() -> categories.delete(gym)).isInstanceOf(CategoryException.class);
    }

    @Test
    void archivingIsStillRefusedForARuleLimitedToAnAccountThatFitsIt() {
        long gym = categories.add("Gym", Scope.PRIVATE).id();
        categories.addRule(new CategoryService.RuleInput("example gym", null, null, everyday.id(), null, null, gym));

        assertThatThrownBy(() -> categories.archive(gym)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.IN_USE));
        assertThat(categories.category(gym).archived()).isFalse();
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

    // ----- budgets (issue #119): merge, archive and delete

    private BudgetService budgets() {
        AccountService accounts = new AccountService(jdbc, CLOCK);
        return new BudgetService(jdbc, CLOCK, manager, accounts, transactions, 80);
    }

    @Test
    void mergingCombinesTheBudgetLimitsInTheSameTransactionAsEverythingElse() {
        BudgetService budgets = budgets();
        budgets.set(groceries, 40000, "EUR");
        long shop = categories.add("Shop", Scope.PRIVATE).id();
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2026-10', 10000, 'EUR', 'x')").param(shop).update();
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2026-09', 30000, 'EUR', 'x')").param(groceries).update();
        int begun = manager.begun;
        int committed = manager.commits;

        categories.merge(shop, groceries);

        assertThat(manager.begun - begun).as("one transaction").isEqualTo(1);
        assertThat(manager.commits - committed).isEqualTo(1);
        assertThat(budgets.steps(groceries)).containsExactly(new BudgetHistory.Step(java.time.YearMonth.of(2026, 9), 30000L),
                new BudgetHistory.Step(java.time.YearMonth.of(2026, 10), 40000L), new BudgetHistory.Step(java.time.YearMonth.of(2026, 11), 50000L));
        assertThat(budgets.steps(shop)).isEmpty();
    }

    @Test
    void aMergeThatCannotHappenLeavesTheBudgetsAlone() {
        BudgetService budgets = budgets();
        budgets.set(groceries, 40000, "EUR");
        long shop = categories.add("Shop", Scope.PRIVATE).id();
        budgets.set(shop, 10000, "EUR");

        assertThatThrownBy(() -> categories.merge(shop, businessCosts)).isInstanceOf(CategoryException.class);

        assertThat(budgets.steps(groceries)).hasSize(1);
        assertThat(budgets.steps(shop)).hasSize(1);
    }

    @Test
    void archivingIsRefusedWhileABudgetLimitAppliesThisMonthAndOnlyThen() {
        BudgetService budgets = budgets();
        budgets.set(groceries, 40000, "EUR");

        assertThat(categories.hasBudgetNow(groceries)).isTrue();
        assertThatThrownBy(() -> categories.archive(groceries)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.BUDGET_CURRENT));
        assertThat(categories.category(groceries).archived()).isFalse();

        // Removed this month, so no limit applies from now on: archiving is allowed, and the row stays.
        budgets.remove(groceries);
        categories.archive(groceries);
        assertThat(categories.category(groceries).archived()).isTrue();
        assertThat(categories.budgetRows(groceries)).isEqualTo(1);
    }

    @Test
    void aCategoryWithABudgetOnlyInThePastCanBeArchivedButNotDeleted() {
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2026-06', 40000, 'EUR', 'x')").param(energy).update();
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2026-08', null, 'EUR', 'x')").param(energy).update();

        assertThat(categories.hasBudgetNow(energy)).isFalse();
        assertThatThrownBy(() -> categories.delete(energy)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.BUDGET_HISTORY));
        categories.archive(energy);
        assertThat(categories.category(energy).archived()).isTrue();
    }

    @Test
    void theDeleteStatementItselfRefusesACategoryThatHasBudgetRows() {
        long pets = categories.add("Pets", Scope.PRIVATE).id();
        assertThat(categories.budgetRows(pets)).isZero();
        // A row that appears between the check and the delete: the statement's own guard (and the foreign key) still stop it.
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = () -> jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2026-11', 100, 'EUR', 'x')")
                .param(pets).update();

        assertThatThrownBy(() -> categories.delete(pets)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.IN_USE));
        assertThat(categories.categories()).extracting(Category::id).contains(pets);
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

    // ----- "no category" chosen by hand (issue #144, docs/decisions/144-no-category-by-hand.md)

    private long markCount() {
        return jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single();
    }

    @Test
    void noCategoryByHandEmptiesTheRuleColumnsAndShowsAsNoneByHand() {
        fictionalSet();
        categories.categoriseNew();
        long r1 = txId("R1");
        assertThat(shown("R1")).isEqualTo("Groceries|RULE");

        categories.setNone(r1);

        assertThat(shown("R1")).isEqualTo("-|NONE_BY_HAND");
        assertThat(categories.assignment(r1).has()).isFalse();
        assertThat(jdbc.sql("select rule_category_id is null and rule_id is null and rules_checked = 1 from transactions where id = ?").param(r1)
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(markCount()).isEqualTo(1);
        categories.setNone(r1);
        assertThat(markCount()).as("choosing it twice stores one row").isEqualTo(1);
    }

    @Test
    void noCategoryByHandReplacesACategoryChoiceAndASkipMarkAndIsRefusedForATransferAndAnUnknownRow() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "chosen", "N1"), bookedFrom(null, -200, "Corner Grocery", "left out", "N2"),
                bookedFrom(null, -300, "Corner Grocery", "transfer", "N3"));
        categories.categoriseNew();
        categories.setHand(txId("N1"), groceries);
        categories.skip(txId("N2"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("N3")).update();

        categories.setNone(txId("N1"));
        categories.setNone(txId("N2"));

        assertThat(shown("N1")).isEqualTo("-|NONE_BY_HAND");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
        assertThat(categories.skipped(txId("N2"))).isFalse();
        assertThatThrownBy(() -> categories.setNone(txId("N3"))).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.TRANSFER));
        assertThatThrownBy(() -> categories.setNone(999_999)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
        assertThat(markCount()).isEqualTo(2);
    }

    @Test
    void aRowMarkedNoCategoryStaysWithoutOneThroughNewPassesAndAnApplyAndIsNotCounted() {
        fictionalSet();
        categories.categoriseNew();
        long r1 = txId("R1");
        categories.setNone(r1);
        // The cleaning step can set a row back to "not looked at"; the mark still wins.
        jdbc.sql("update transactions set rules_checked = 0 where id = ?").param(r1).update();

        categories.categoriseNew();

        assertThat(shown("R1")).isEqualTo("-|NONE_BY_HAND");
        assertThat(jdbc.sql("select rules_checked from transactions where id = ?").param(r1).query(Integer.class).single()).isEqualTo(1);

        categories.deleteRule(categories.rules().get(0).id());
        categories.addRule(byCounterparty("corner grocery", eatingOut));
        ApplyPreview preview = categories.preview();
        assertThat(preview.keptByHand()).isEqualTo(1);
        assertThat(preview.changed() + preview.added() + preview.removed() + preview.otherRule()).as("nothing for the marked row").isZero();
        categories.apply(preview.fingerprint());
        assertThat(shown("R1")).isEqualTo("-|NONE_BY_HAND");
        assertThat(jdbc.sql("select rule_category_id is null and rule_id is null from transactions where id = ?").param(r1).query(Integer.class)
                .single()).isEqualTo(1);
    }

    @Test
    void aMarkedRowIsNotInTheInboxNorCaughtNorCountedByARememberedRuleAndStaysInTheNoCategoryFilter() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "marked", "N1"), bookedFrom(null, -200, "Corner Grocery", "open", "N2"),
                bookedFrom(null, -300, "Corner Grocery", "source", "N3"));
        categories.categoriseNew();
        categories.setNone(txId("N1"));
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactlyInAnyOrder("N2", "N3");
        assertThat(transactions.reviewInboxCount()).isEqualTo(2);
        categories.setHand(txId("N3"), groceries);
        var input = byCounterparty("corner grocery", groceries);

        assertThat(categories.countCaught(input, txId("N3")).count()).isEqualTo(1);
        assertThat(categories.rememberRule(input, txId("N3"))).isEqualTo(1);

        assertThat(shown("N1")).isEqualTo("-|NONE_BY_HAND");
        assertThat(shown("N2")).isEqualTo("Groceries|RULE");
        TransactionFilter none = new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.NO_CATEGORY);
        assertThat(transactions.search(none, 0).items()).extracting(t -> t.reference()).containsExactly("N1");
    }

    @Test
    void aCategoryChoiceReplacesTheMarkAndRemovingTheMarkRunsTheRules() {
        fictionalSet();
        categories.categoriseNew();
        long r1 = txId("R1");
        long r3 = txId("R3");
        categories.setNone(r1);
        categories.setNone(r3);

        categories.setHand(r3, eatingOut);
        categories.removeHand(r1);

        assertThat(shown("R3")).isEqualTo("Eating out|HAND");
        assertThat(shown("R1")).as("a matching rule gives its category again").isEqualTo("Groceries|RULE");
        assertThat(markCount()).isZero();
        categories.setNone(txId("R2"));
        categories.deleteRule(categories.rules().get(1).id());
        categories.removeHand(txId("R2"));
        assertThat(shown("R2")).isEqualTo("-|NONE");
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).contains("R2");
    }

    @Test
    void aMarkedRowCannotBeLeftOutOfTheInboxAndCountsAsKeptByHandBesideACategoryChoice() {
        fictionalSet();
        categories.categoriseNew();
        categories.setNone(txId("R1"));
        categories.setHand(txId("R3"), eatingOut);

        assertThatThrownBy(() -> categories.skip(txId("R1"))).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_SKIPPABLE));
        assertThat(categories.keptByHand()).isEqualTo(2);
    }

    @Test
    void aPendingBankRowMarkedNoCategoryIsKeptWhenTheBankStopsReportingIt() {
        DeliveredTransaction marked = new DeliveredTransaction(DAY, null, -500, "EUR", "Corner Grocery", null, "pending one", TransactionStatus.PENDING,
                null, "raw");
        DeliveredTransaction plain = new DeliveredTransaction(DAY, null, -600, "EUR", "Corner Grocery", null, "pending two", TransactionStatus.PENDING,
                null, "raw");
        transactions.deliverFromBank(everyday.id(), List.of(marked, plain), null);
        long markedId = jdbc.sql("select id from transactions where description = 'pending one'").query(Long.class).single();
        categories.setNone(markedId);

        var report = transactions.deliverFromBank(everyday.id(), List.of(), null);

        assertThat(report.pendingRemoved()).isEqualTo(1);
        assertThat(report.pendingKept()).isEqualTo(1);
        assertThat(transactions.get(markedId).noLongerReported()).isTrue();
        assertThat(categories.assignment(markedId).how()).isEqualTo(Assignment.How.NONE_BY_HAND);
    }

    // ----- hard rule 11

    @Test
    void noRuleTextIbanCategoryNameOrAmountIsWrittenToTheLog() {
        LogCapture log = LogCapture.open();
        try (log) {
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
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("secretcounterparty", "secretwords", "SecretCategoryName", "NL10SHOP0000000101", "Corner Grocery",
                "Example Energy", "12.34", "1234", "BAD IBAN");
    }

    // ----- the inbox start date (issue #309)

    private long rowCount(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    @Test
    void rowsBeforeTheInboxStartDateAreNotInTheInboxNorItsCountsAndTheDayItselfIs() {
        LocalDate start = LocalDate.of(2026, 10, 1);
        new InboxStartService(jdbc, CLOCK).set(start);
        deliver(everyday, bookedOn(start.minusDays(1), "Corner Grocery", "BEFORE"), bookedOn(start, "Corner Grocery", "ON"),
                bookedOn(start.plusDays(5), "Corner Grocery", "AFTER"));

        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactlyInAnyOrder("ON", "AFTER");
        assertThat(transactions.reviewInboxCount()).isEqualTo(2);
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(1);
        assertThat(groupOf("ON")).containsExactlyInAnyOrder(txId("ON"), txId("AFTER"));
        assertThat(categories.inboxOfCounterparty(txId("BEFORE"))).as("a row before the date answers as a row not in the inbox").isEmpty();
    }

    @Test
    void aRowBeforeTheInboxStartDateIsSkippedAndNotCountedWhenSetWithTheGroup() {
        new InboxStartService(jdbc, CLOCK).set(LocalDate.of(2026, 10, 1));
        deliver(everyday, bookedOn(LocalDate.of(2026, 9, 30), "Corner Grocery", "BEFORE"), bookedOn(LocalDate.of(2026, 10, 1), "Corner Grocery", "ON"));

        int set = categories.setHandForCounterparty(txId("ON"), List.of(txId("BEFORE"), txId("ON")), groceries);

        assertThat(set).isEqualTo(1);
        assertThat(shown("ON")).isEqualTo("Groceries|HAND");
        assertThat(shown("BEFORE")).isEqualTo("-|NONE");
    }

    @Test
    void movingTheInboxStartDateChangesTheInboxAndCountsAndChangesNoRow() {
        InboxStartService start = new InboxStartService(jdbc, CLOCK);
        start.set(LocalDate.of(2026, 10, 1));
        deliver(everyday, bookedOn(LocalDate.of(2026, 7, 1), "Corner Grocery", "JUL"), bookedOn(LocalDate.of(2026, 8, 15), "Corner Grocery", "AUG"),
                bookedOn(LocalDate.of(2026, 9, 15), "Corner Grocery", "SEP"), bookedOn(LocalDate.of(2026, 10, 15), "Corner Grocery", "OCT"));
        categories.skip(txId("SEP"));
        categories.setNone(txId("AUG"));
        long[] before = {rowCount("transactions"), rowCount("transaction_category"), rowCount("transaction_review_skip"), rowCount("transaction_no_category")};

        assertThat(transactions.reviewInboxCount()).isEqualTo(1);
        assertThat(transactions.olderUncategorisedCount()).isEqualTo(1);
        start.set(LocalDate.of(2026, 1, 1));
        assertThat(transactions.reviewInbox(0).items()).as("moving it earlier brings the row back").extracting(t -> t.reference())
                .containsExactlyInAnyOrder("JUL", "OCT");
        assertThat(transactions.reviewInboxCount()).isEqualTo(2);
        assertThat(transactions.olderUncategorisedCount()).isZero();
        start.set(LocalDate.of(2026, 10, 1));
        assertThat(transactions.reviewInboxCount()).as("moving it later takes it out again").isEqualTo(1);

        assertThat(new long[] {rowCount("transactions"), rowCount("transaction_category"), rowCount("transaction_review_skip"),
                rowCount("transaction_no_category")}).isEqualTo(before);
    }

    @Test
    void aRememberedRuleStillCatchesAndCountsRowsFromBeforeTheInboxStartDate() {
        new InboxStartService(jdbc, CLOCK).set(LocalDate.of(2026, 10, 1));
        deliver(everyday, bookedOn(LocalDate.of(2026, 3, 1), "Corner Grocery", "OLD"), bookedOn(LocalDate.of(2026, 10, 3), "Corner Grocery", "SRC"));
        categories.setHand(txId("SRC"), groceries);
        var input = byCounterparty("corner grocery", groceries);

        assertThat(categories.countCaught(input, txId("SRC")).count()).isEqualTo(1);
        assertThat(categories.rememberRule(input, txId("SRC"))).isEqualTo(1);
        assertThat(shown("OLD")).isEqualTo("Groceries|RULE");
    }

    // ----- several rows of one counterparty (issue #147)

    private static DeliveredTransaction bookedOn(LocalDate date, String counterparty, String reference) {
        return new DeliveredTransaction(date, null, -1000, "EUR", counterparty, "NL10SHOP0000000101", "payment", TransactionStatus.BOOKED, reference, "raw");
    }

    private List<Long> groupOf(String reference) {
        return categories.inboxOfCounterparty(txId(reference)).orElseThrow().ids();
    }

    private long handChoices() {
        return jdbc.sql("select count(*) from transaction_category").query(Long.class).single();
    }

    @Test
    void theGroupOfACounterpartyIsTheInboxRowsWithTheSameFoldedNameAndScopeOnly() {
        deliver(everyday,
                booked(-1000, "Corner Grocery", "one", "G1"),
                booked(-1100, "corner  grocery", "two", "G2"),
                booked(-1200, "Example Energy", "three", "G3"),
                booked(-1300, "Corner Grocery", "hand", "G4"),
                booked(-1400, "Corner Grocery", "rule", "G5"),
                booked(-1500, "Corner Grocery", "left out", "G6"),
                booked(-1600, "Corner Grocery", "split", "G7"),
                new DeliveredTransaction(DAY, null, -1700, "EUR", "Corner Grocery", null, "pending", TransactionStatus.PENDING, "G8", "raw"),
                booked(-1800, "Corner Grocery", "transfer", "G9"));
        deliver(company, booked(-1900, "Corner Grocery", "business", "G10"));
        categories.setHand(txId("G4"), groceries);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(groceries, txId("G5")).update();
        categories.skip(txId("G6"));
        categories.setSplit(txId("G7"), List.of(part(groceries, "5.00"), part(eatingOut, "")));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("G9")).update();

        CategoryService.CounterpartyGroup group = categories.inboxOfCounterparty(txId("G1")).orElseThrow();

        assertThat(group.ids()).containsExactlyInAnyOrder(txId("G1"), txId("G2"));
        assertThat(group.more()).isFalse();
        assertThat(group.scope()).isEqualTo(Scope.PRIVATE);
        assertThat(group.counterparty()).isEqualTo("Corner Grocery");
        assertThat(groupOf("G2")).containsExactlyInAnyOrder(txId("G1"), txId("G2"));
        assertThat(groupOf("G10")).containsExactly(txId("G10"));
    }

    @Test
    void rowsPerCategoryCountsWhatShowsAHandChoiceARuleResultAndSplitPartsButNotWhatIsHidden() {
        deliver(everyday, booked(-1000, "Corner Grocery", "hand", "R1"), booked(-1100, "Corner Grocery", "rule", "R2"),
                booked(-1200, "Corner Grocery", "rule under hand", "R3"), booked(-1300, "Corner Grocery", "rule under none", "R4"),
                booked(-1400, "Corner Grocery", "split", "R5"), booked(-1500, "Corner Grocery", "rule under split", "R6"));
        categories.setHand(txId("R1"), groceries);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(groceries, txId("R2")).update();
        categories.setHand(txId("R3"), energy);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(groceries, txId("R3")).update();
        categories.setNone(txId("R4"));
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(groceries, txId("R4")).update();
        categories.setSplit(txId("R5"), List.of(part(energy, "5.00"), part(eatingOut, "")));
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(groceries, txId("R6")).update();
        categories.setSplit(txId("R6"), List.of(part(energy, "5.00"), part(eatingOut, "")));

        assertThat(categories.rowsPerCategory()).containsOnly(java.util.Map.entry(groceries, 2L), java.util.Map.entry(energy, 3L),
                java.util.Map.entry(eatingOut, 2L));
    }

    @Test
    void aRowWithoutACounterpartyOrOutsideTheInboxHasNoGroup() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Corner Grocery", "two", "G2"),
                new DeliveredTransaction(DAY, null, -1200, "EUR", null, null, "no name", TransactionStatus.BOOKED, "G3", "raw"));
        categories.setHand(txId("G2"), groceries);

        assertThat(categories.inboxOfCounterparty(txId("G3"))).isEmpty();
        assertThat(categories.inboxOfCounterparty(txId("G2"))).isEmpty();
        assertThat(categories.inboxOfCounterparty(99999)).isEmpty();
    }

    @Test
    void aGroupIsTheNewestFiftyRowsNewestFirstAndSaysThereAreMore() {
        List<DeliveredTransaction> batch = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            batch.add(bookedOn(DAY.minusDays(i / 2), "Corner Grocery", "B" + i));
        }
        deliver(everyday, batch.toArray(new DeliveredTransaction[0]));

        CategoryService.CounterpartyGroup group = categories.inboxOfCounterparty(txId("B0")).orElseThrow();

        assertThat(group.ids()).hasSize(50).doesNotContain(txId("B50"));
        assertThat(group.more()).isTrue();
        List<String> order = group.ids().stream()
                .map(id -> jdbc.sql("select booking_date || ' ' || printf('%06d', id) from transactions where id = ?").param(id).query(String.class).single())
                .toList();
        assertThat(order).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void severalRowsGetOneHandChoiceEachWithoutARuleAndTheRuleColumnsStayAsTheyWere() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Corner Grocery", "two", "G2"),
                booked(-1200, "Corner Grocery", "three", "G3"), booked(-1300, "Corner Grocery", "four", "G4"));
        long before = categories.rules().size();

        int set = categories.setHandForCounterparty(txId("G1"), List.of(txId("G1"), txId("G2"), txId("G3")), eatingOut);

        assertThat(set).isEqualTo(3);
        assertThat(shown("G1")).isEqualTo("Eating out|HAND");
        assertThat(shown("G3")).isEqualTo("Eating out|HAND");
        assertThat(shown("G4")).isEqualTo("-|NONE");
        assertThat(handChoices()).isEqualTo(3);
        assertThat(categories.rules()).hasSize((int) before);
        assertThat(jdbc.sql("select count(*) from transactions where rule_category_id is not null or rule_id is not null").query(Long.class).single())
                .isZero();
        assertThat(groupOf("G4")).containsExactly(txId("G4"));
    }

    @Test
    void aRowThatLeftTheInboxBetweenReadingAndWritingKeepsItsOwnChoiceAndIsNotCounted() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Corner Grocery", "two", "G2"),
                booked(-1200, "Corner Grocery", "three", "G3"));
        List<Long> shownIds = groupOf("G1");
        categories.setHand(txId("G2"), groceries);

        int set = categories.setHandForCounterparty(txId("G1"), shownIds, eatingOut);

        assertThat(set).isEqualTo(2);
        assertThat(shown("G2")).isEqualTo("Groceries|HAND");
        assertThat(shown("G1")).isEqualTo("Eating out|HAND");
    }

    @Test
    void severalRowsAreRefusedWithNothingStoredForAnotherCounterpartyATransferTheWrongCategoryAndTheWrongNumberOfRows() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Corner Grocery", "two", "G2"),
                booked(-1200, "Example Energy", "three", "G3"), booked(-1300, "Corner Grocery", "transfer", "G4"));
        deliver(company, booked(-1400, "Corner Grocery", "business", "G5"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("G4")).update();
        long archived = categories.add("Old", null).id();
        categories.archive(archived);
        long source = txId("G1");

        assertRefused(source, List.of(txId("G1"), txId("G3")), eatingOut, Reason.NOT_SAME_COUNTERPARTY);
        assertRefused(source, List.of(txId("G1"), txId("G5")), eatingOut, Reason.NOT_SAME_COUNTERPARTY);
        assertRefused(source, List.of(txId("G1"), txId("G4")), eatingOut, Reason.TRANSFER);
        assertRefused(source, List.of(txId("G1"), 99999L), eatingOut, Reason.NOT_FOUND);
        assertRefused(source, List.of(txId("G1")), archived, Reason.ARCHIVED);
        assertRefused(source, List.of(txId("G1")), businessCosts, Reason.SCOPE_CONFLICT);
        assertRefused(source, List.of(txId("G1")), 99999, Reason.UNKNOWN_CATEGORY);
        assertRefused(source, List.of(), eatingOut, Reason.NOTHING_CHOSEN);
        assertRefused(99999, List.of(txId("G1")), eatingOut, Reason.NOT_FOUND);
        List<Long> tooMany = new ArrayList<>();
        for (long i = 1; i <= 51; i++) {
            tooMany.add(i);
        }
        assertRefused(source, tooMany, eatingOut, Reason.TOO_MANY_CHOSEN);
        assertThat(handChoices()).isZero();
    }

    private void assertRefused(long source, List<Long> ids, long category, Reason reason) {
        assertThatThrownBy(() -> categories.setHandForCounterparty(source, ids, category)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(reason));
    }

    // ----- rows chosen on the transactions page (issue #262)

    @Test
    void rowsChosenOnThePageGetOneHandChoiceEachWhateverTheyHadBeforeAndOtherRowsAreLeftAlone() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "P1"), booked(-1100, "Example Gym", "two", "P2"),
                booked(-1200, "Example Energy", "three", "P3"), booked(-1300, "Example Energy", "four", "P4"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        categories.setHand(txId("P2"), energy);
        categories.setNone(txId("P3"));
        long before = categories.rules().size();

        int set = categories.setHandForTransactions(List.of(txId("P1"), txId("P2"), txId("P3"), txId("P1")), eatingOut);

        assertThat(set).isEqualTo(3);
        assertThat(shown("P1")).isEqualTo("Eating out|HAND");
        assertThat(shown("P2")).isEqualTo("Eating out|HAND");
        assertThat(shown("P3")).isEqualTo("Eating out|HAND");
        assertThat(shown("P4")).isEqualTo("-|NONE");
        assertThat(categories.rules()).hasSize((int) before);
        assertThat(jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single()).isZero();
    }

    @Test
    void rowsChosenOnThePageAreRefusedWithNothingStoredForATransferAScopeThatDoesNotFitAnArchivedCategoryAndTheWrongNumberOfRows() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "Q1"), booked(-1300, "Corner Grocery", "transfer", "Q2"));
        deliver(company, booked(-1400, "Corner Grocery", "business", "Q3"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("Q2")).update();
        long archived = categories.add("Old", null).id();
        categories.archive(archived);

        assertRowsRefused(List.of(txId("Q1"), txId("Q2")), eatingOut, Reason.TRANSFER);
        assertRowsRefused(List.of(txId("Q1"), txId("Q3")), groceries, Reason.SCOPE_CONFLICT);
        assertRowsRefused(List.of(txId("Q1"), 99999L), eatingOut, Reason.NOT_FOUND);
        assertRowsRefused(List.of(txId("Q1")), archived, Reason.ARCHIVED);
        assertRowsRefused(List.of(txId("Q1")), 99999, Reason.UNKNOWN_CATEGORY);
        assertRowsRefused(List.of(), eatingOut, Reason.NOTHING_CHOSEN);
        List<Long> tooMany = new ArrayList<>();
        for (long i = 1; i <= 51; i++) {
            tooMany.add(i);
        }
        assertRowsRefused(tooMany, eatingOut, Reason.TOO_MANY_CHOSEN);
        assertThat(handChoices()).isZero();
    }

    private void assertRowsRefused(List<Long> ids, long category, Reason reason) {
        assertThatThrownBy(() -> categories.setHandForTransactions(ids, category)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void settingSeveralRowsLogsOnlyACount() {
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            deliver(everyday, booked(-1234, "Corner Grocery", "one", "G1"));
            categories.setHandForCounterparty(txId("G1"), List.of(txId("G1")), eatingOut);
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                .contains("Set a category by hand on 1 transactions of one counterparty")
                .noneMatch(m -> m.contains("Corner") || m.contains("12.34") || m.contains("NL10"));
    }

    @Test
    void severalRowsAreLeftUncategorisedWithSkipMarksOnlyAndAgainStoresNothingTwice() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Corner Grocery", "two", "G2"),
                booked(-1200, "Corner Grocery", "three", "G3"), booked(-1300, "Corner Grocery", "four", "G4"));
        long rules = categories.rules().size();

        int first = categories.skipForCounterparty(txId("G1"), List.of(txId("G1"), txId("G2")));
        int again = categories.skipForCounterparty(txId("G3"), List.of(txId("G1"), txId("G3")));

        assertThat(first).isEqualTo(2);
        assertThat(again).isEqualTo(1);
        assertThat(categories.skipped(txId("G1"))).isTrue();
        assertThat(categories.skipped(txId("G3"))).isTrue();
        assertThat(handChoices()).isZero();
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single()).isZero();
        assertThat(categories.rules()).hasSize((int) rules);
        assertThat(categories.skipForCounterparty(txId("G4"), List.of(txId("G1"), txId("G2"), txId("G3")))).isZero();
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void aRowThatLeftTheInboxBeforeTheSkipWriteIsLeftAloneAndNotCounted() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Corner Grocery", "two", "G2"),
                booked(-1200, "Corner Grocery", "three", "G3"), booked(-1300, "Corner Grocery", "four", "G4"));
        List<Long> shownIds = groupOf("G1");
        categories.setHand(txId("G2"), groceries);
        categories.setNone(txId("G3"));

        int left = categories.skipForCounterparty(txId("G1"), shownIds);

        assertThat(left).isEqualTo(2);
        assertThat(shown("G2")).isEqualTo("Groceries|HAND");
        assertThat(categories.skipped(txId("G2"))).isFalse();
        assertThat(categories.skipped(txId("G3"))).isFalse();
    }

    @Test
    void leavingSeveralRowsUncategorisedIsRefusedWithNothingStoredForTheSameReasonsAsSettingACategory() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "G1"), booked(-1100, "Example Energy", "two", "G2"),
                booked(-1300, "Corner Grocery", "transfer", "G4"));
        deliver(company, booked(-1400, "Corner Grocery", "business", "G5"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("G4")).update();
        List<Long> tooMany = new ArrayList<>();
        for (long i = 1; i <= 51; i++) {
            tooMany.add(i);
        }
        java.util.Map<Reason, java.util.function.Supplier<Object>> cases = new java.util.LinkedHashMap<>();
        cases.put(Reason.NOT_SAME_COUNTERPARTY, () -> categories.skipForCounterparty(txId("G1"), List.of(txId("G1"), txId("G2"))));
        cases.put(Reason.TRANSFER, () -> categories.skipForCounterparty(txId("G1"), List.of(txId("G1"), txId("G4"))));
        cases.put(Reason.NOTHING_CHOSEN, () -> categories.skipForCounterparty(txId("G1"), List.of()));
        cases.put(Reason.TOO_MANY_CHOSEN, () -> categories.skipForCounterparty(txId("G1"), tooMany));
        cases.put(Reason.NOT_FOUND, () -> categories.skipForCounterparty(99999, List.of(txId("G1"))));
        cases.forEach((reason, call) -> assertThatThrownBy(call::get).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(reason)));
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isZero();
    }

    @Test
    void rowsOfDifferentCounterpartiesGetOneHandChoiceEachWithoutARuleAndAnotherScopeNeedsACategoryForBoth() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "M1"), booked(-1100, "Example Gym", "two", "M2"),
                new DeliveredTransaction(DAY, null, -1200, "EUR", null, null, "no name", TransactionStatus.BOOKED, "M3", "raw"));
        deliver(company, booked(-1300, "Example Client BV", "business", "M4"));
        long both = categories.add("Both scopes", null).id();
        long rules = categories.rules().size();

        assertThat(categories.setHandForRows(List.of(txId("M1"), txId("M2"), txId("M3")), groceries)).isEqualTo(3);
        assertThat(handChoices()).isEqualTo(3);
        assertThat(categories.rules()).hasSize((int) rules);
        assertThat(categories.setHandForRows(List.of(txId("M1"), txId("M4"), txId("M4")), both)).isEqualTo(1);
        assertThat(shown("M4")).isEqualTo("Both scopes|HAND");
        assertThat(shown("M1")).isEqualTo("Groceries|HAND");
    }

    @Test
    void severalRowsOfAnyCounterpartyAreRefusedWithNothingStoredAndARowThatLeftTheInboxIsNotCounted() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "M1"), booked(-1100, "Example Gym", "two", "M2"),
                booked(-1200, "Example Energy", "transfer", "M3"));
        deliver(company, booked(-1300, "Example Client BV", "business", "M4"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("M3")).update();
        long archived = categories.add("Old", null).id();
        categories.archive(archived);
        java.util.Map<Reason, java.util.function.Supplier<Object>> cases = new java.util.LinkedHashMap<>();
        cases.put(Reason.SCOPE_CONFLICT, () -> categories.setHandForRows(List.of(txId("M1"), txId("M4")), groceries));
        cases.put(Reason.TRANSFER, () -> categories.setHandForRows(List.of(txId("M1"), txId("M3")), groceries));
        cases.put(Reason.NOT_FOUND, () -> categories.setHandForRows(List.of(txId("M1"), 99999L), groceries));
        cases.put(Reason.NOTHING_CHOSEN, () -> categories.setHandForRows(List.of(), groceries));
        cases.put(Reason.UNKNOWN_CATEGORY, () -> categories.setHandForRows(List.of(txId("M1")), 99999));
        cases.put(Reason.ARCHIVED, () -> categories.setHandForRows(List.of(txId("M1")), archived));
        List<Long> tooMany = new ArrayList<>();
        for (long i = 1; i <= 51; i++) {
            tooMany.add(i);
        }
        cases.put(Reason.TOO_MANY_CHOSEN, () -> categories.setHandForRows(tooMany, groceries));
        cases.forEach((reason, call) -> assertThatThrownBy(call::get).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(reason)));
        assertThat(handChoices()).isZero();

        categories.setNone(txId("M2"));
        assertThat(categories.setHandForRows(List.of(txId("M1"), txId("M2")), groceries)).isEqualTo(1);
        assertThat(categories.setHandForRows(List.of(txId("M1"), txId("M2")), groceries)).isZero();
        assertThat(categories.transfersAmong(List.of(txId("M1"), txId("M3")))).containsExactly(txId("M3"));
    }

    @Test
    void theCountOfACounterpartyIsWhatItsGroupHoldsBeforeThePageLimitOneScopeAtATime() {
        List<DeliveredTransaction> many = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            many.add(booked(-100 - i, "Corner Grocery", "row " + i, "C" + i));
        }
        deliver(everyday, many.toArray(new DeliveredTransaction[0]));
        deliver(everyday, booked(-1, "corner  grocery", "spaced", "S1"), booked(-2, "CORNER GROCERY ", "upper", "S2"), booked(-3, "Example Gym", "alone", "ALONE"),
                booked(-4, "Corner Grocery", "hand", "HAND"), booked(-5, "Corner Grocery", "transfer", "TR"),
                new DeliveredTransaction(DAY, null, -6, "EUR", null, null, "no name", TransactionStatus.BOOKED, "NONAME", "raw"));
        deliver(company, booked(-7, "Corner Grocery", "business", "B1"));
        categories.setHand(txId("HAND"), groceries);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("TR")).update();

        Map<Long, Long> counts = categories.inboxCountsOfCounterparty(List.of(txId("C0"), txId("S1"), txId("S2"), txId("ALONE"), txId("B1"), txId("TR"), txId("HAND"),
                txId("NONAME"), 99999L));

        assertThat(counts).containsOnly(Map.entry(txId("C0"), 62L), Map.entry(txId("S1"), 62L), Map.entry(txId("S2"), 62L), Map.entry(txId("ALONE"), 1L),
                Map.entry(txId("B1"), 1L), Map.entry(txId("TR"), 62L));
        assertThat(categories.inboxOfCounterparty(txId("C0")).orElseThrow().ids()).hasSize(TransactionService.PAGE_SIZE);
        assertThat(categories.inboxCountsOfCounterparty(List.of())).isEmpty();
    }

    @Test
    void usageSetByAndTheDeleteGuardCountOnlyTheRuleResultsThatShow() {
        deliver(everyday, booked(-100, "Corner Grocery", "shows", "U1"), booked(-200, "Corner Grocery", "under hand", "U2"),
                booked(-300, "Corner Grocery", "under split", "U3"), booked(-400, "Corner Grocery", "transfer", "U4"));
        long rule = categories.addRule(byCounterparty("corner grocery", groceries)).id();
        categories.categoriseNew();
        categories.setHand(txId("U2"), eatingOut);
        categories.setSplit(txId("U3"), List.of(part(eatingOut, "1.00"), part(energy, "")));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("U4")).update();

        assertThat(categories.usage(groceries).byRule()).isEqualTo(1);
        assertThat(categories.setBy(rule)).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transactions where rule_category_id = ?").param(groceries).query(Long.class).single()).isEqualTo(4);

        categories.removeHand(txId("U2"));
        assertThat(categories.setBy(rule)).isEqualTo(2);
        categories.removeSplit(txId("U3"));
        assertThat(categories.usage(groceries).byRule()).isEqualTo(3);
    }

    @Test
    void aCategoryWhoseOnlyRuleResultsAreHiddenCanBeDeletedAndTheHiddenColumnsAreEmptiedButAShowingOneStopsIt() {
        long spare = categories.add("Spare", Scope.PRIVATE).id();
        deliver(everyday, booked(-100, "Corner Grocery", "under hand", "U1"), booked(-200, "Corner Grocery", "transfer", "U2"));
        jdbc.sql("update transactions set rule_category_id = ? where id in (?, ?)").params(spare, txId("U1"), txId("U2")).update();
        categories.setHand(txId("U1"), groceries);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("U2")).update();
        assertThat(categories.usage(spare).unused()).isTrue();

        categories.delete(spare);

        assertThat(categories.categories()).noneMatch(c -> c.id() == spare);
        assertThat(jdbc.sql("select count(*) from transactions where rule_category_id is not null or rule_id is not null").query(Long.class).single()).isZero();
        assertThat(shown("U1")).isEqualTo("Groceries|HAND");

        long other = categories.add("Other spare", Scope.PRIVATE).id();
        deliver(everyday, booked(-300, "Corner Grocery", "shows", "U3"));
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(other, txId("U3")).update();
        assertThatThrownBy(() -> categories.delete(other)).isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.IN_USE));
        assertThat(categories.categories()).anyMatch(c -> c.id() == other);
    }

    @Test
    void applyingTheRulesRefreshesTheHiddenRuleColumnsUnderAHandChoiceAndASplitButCountsOnlyWhatChangesWhatShows() {
        deliver(everyday, booked(-10000, "Corner Grocery", "split", "A1"), booked(-300, "Corner Grocery", "hand", "A2"), booked(-400, "Corner Grocery", "plain", "A3"),
                booked(-500, "Corner Grocery", "none", "A4"));
        categories.categoriseNew();
        categories.setSplit(txId("A1"), List.of(part(groceries, "60.00"), part(shopping(), "")));
        categories.setHand(txId("A2"), eatingOut);
        categories.setNone(txId("A4"));
        categories.addRule(byCounterparty("corner grocery", energy));

        ApplyPreview preview = categories.preview();

        assertThat(preview.total()).as("only the plain row changes what shows").isEqualTo(1);
        assertThat(categories.apply(preview.fingerprint()).changed()).isEqualTo(1);
        assertThat(jdbc.sql("select rule_category_id from transactions where id in (?, ?, ?)").params(txId("A1"), txId("A2"), txId("A3")).query(Long.class).list())
                .containsOnly(energy);
        assertThat(ruleColumns("A4")).isEqualTo("1|-|-");
        assertThat(shown("A2")).isEqualTo("Eating out|HAND");
        assertThat(categories.assignment(txId("A1")).how()).isEqualTo(Assignment.How.SPLIT);
        assertThat(categories.preview().total()).isZero();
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

    @Test
    void aRulesSetByCountLeavesOutTransfersAndCountsThemAgainWhenTheyAreNoLongerOne() {
        long gymRule = categories.addRule(byCounterparty("example gym", eatingOut)).id();
        deliver(everyday, booked(-1500, "Example Gym", "Membership", "S1"), booked(-1500, "Example Gym", "Membership", "S2"));
        categories.categoriseNew();
        assertThat(categories.setBy(gymRule)).isEqualTo(2);

        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("S2")).update();
        assertThat(categories.setBy(gymRule)).isEqualTo(1);
        assertThat(ruleColumns("S2")).isEqualTo(ruleColumns("S1"));

        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("S1")).update();
        assertThat(categories.setBy(gymRule)).isZero();

        jdbc.sql("update transactions set is_transfer = 0").update();
        assertThat(categories.setBy(gymRule)).isEqualTo(2);
    }

    // ----- the review inbox and remembering a correction as a rule (issue #92)

    private static final String ENERGY_IBAN = "NL10SHOP0000000101";
    private static final String OTHER_IBAN = "NL80SHOP0000000102";

    private static DeliveredTransaction bookedFrom(String iban, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(DAY, null, cents, "EUR", counterparty, iban, description, TransactionStatus.BOOKED, reference, "raw");
    }

    private static DeliveredTransaction pendingFrom(String iban, long cents, String counterparty, String description) {
        return new DeliveredTransaction(DAY, null, cents, "EUR", counterparty, iban, description, TransactionStatus.PENDING, null, "raw");
    }

    private long txByDescription(String description) {
        return jdbc.sql("select id from transactions where description = ?").param(description).query(Long.class).single();
    }

    private long ruleCount() {
        return jdbc.sql("select count(*) from category_rule").query(Long.class).single();
    }

    private long ruleColumnsSet() {
        return jdbc.sql("select count(*) from transactions where rule_category_id is not null or rule_id is not null").query(Long.class).single();
    }

    private RuleOffer offerOf(long transactionId) {
        return categories.offer(transactionId).orElseThrow();
    }

    @Test
    void skippingTakesABookedRowWithoutACategoryOutOfTheInboxAndPuttingItBackReturnsIt() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "plain", "K1"));
        long id = txId("K1");
        categories.categoriseNew();
        assertThat(transactions.reviewInboxCount()).isEqualTo(1);

        categories.skip(id);

        assertThat(categories.skipped(id)).isTrue();
        assertThat(transactions.reviewInboxCount()).isZero();
        assertThat(categories.assignment(id).has()).isFalse();
        categories.skip(id);
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isEqualTo(1);

        categories.unskip(id);

        assertThat(categories.skipped(id)).isFalse();
        assertThat(transactions.reviewInboxCount()).isEqualTo(1);
        assertThatThrownBy(() -> categories.unskip(999_999)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
    }

    @Test
    void skippingIsRefusedForAPendingRowARowWithACategoryAndAnUnknownRowAndStoresNothing() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "by hand", "K1"), bookedFrom(null, -200, "Example Energy", "by rule", "K2"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(pendingFrom(null, -300, "Corner Grocery", "pending row")));
        categories.addRule(byCounterparty("example energy", energy));
        categories.categoriseNew();
        categories.setHand(txId("K1"), groceries);

        for (long id : new long[] {txId("K1"), txId("K2"), txByDescription("pending row")}) {
            assertThatThrownBy(() -> categories.skip(id)).isInstanceOfSatisfying(CategoryException.class,
                    e -> assertThat(e.reason()).isEqualTo(Reason.NOT_SKIPPABLE));
        }
        assertThatThrownBy(() -> categories.skip(999_999)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
        assertThat(jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single()).isZero();
    }

    @Test
    void settingACategoryByHandRemovesTheSkipMarkAndTheInboxHoldsExactlyTheBookedRowsWithoutAnyChoice() {
        deliver(everyday,
                bookedFrom(null, -100, "Corner Grocery", "in inbox", "K1"),
                bookedFrom(null, -200, "Corner Grocery", "skipped", "K2"),
                bookedFrom(null, -300, "Corner Grocery", "by hand", "K3"),
                bookedFrom(null, -400, "Example Energy", "by rule", "K4"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(pendingFrom(null, -500, "Corner Grocery", "pending row")));
        categories.addRule(byCounterparty("example energy", energy));
        categories.categoriseNew();
        categories.setHand(txId("K3"), groceries);
        categories.skip(txId("K2"));

        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactly("K1");
        assertThat(transactions.reviewInboxCount()).isEqualTo(1);

        categories.setHand(txId("K2"), groceries);

        assertThat(categories.skipped(txId("K2"))).isFalse();
        assertThat(categories.assignment(txId("K2")).how()).isEqualTo(Assignment.How.HAND);
        categories.removeHand(txId("K2"));
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactlyInAnyOrder("K1", "K2");
    }

    @Test
    void theOfferComesOnlyAfterAHandChoiceAndPrefillsTheIbanElseTheCounterpartyAndTheDirection() {
        deliver(everyday,
                bookedFrom(ENERGY_IBAN, -8000, "Example Energy", "bill", "K1"),
                bookedFrom(null, -1234, "Corner Grocery", "card", "K2"),
                bookedFrom(null, 250000, "", "no names", "K3"),
                bookedFrom(null, 5000, "Example Client BV", "refund", "K4"));
        assertThat(categories.offer(txId("K1"))).isEmpty();

        categories.setHand(txId("K1"), energy);
        categories.setHand(txId("K2"), groceries);
        categories.setHand(txId("K3"), income);
        categories.setHand(txId("K4"), income);

        RuleOffer withIban = offerOf(txId("K1"));
        assertThat(withIban.iban()).isEqualTo(ENERGY_IBAN);
        assertThat(withIban.counterparty()).isNull();
        assertThat(withIban.direction()).isEqualTo(TransactionFilter.Direction.OUT);
        assertThat(withIban.categoryId()).isEqualTo(energy);
        RuleOffer withName = offerOf(txId("K2"));
        assertThat(withName.iban()).isNull();
        assertThat(withName.counterparty()).isEqualTo("Corner Grocery");
        assertThat(offerOf(txId("K4")).direction()).isEqualTo(TransactionFilter.Direction.IN);
        assertThat(categories.offer(txId("K3"))).isEmpty();
        assertThat(categories.offer(999_999)).isEmpty();
    }

    @Test
    void countingCaughtRowsCountsTheOtherInboxRowsTheRuleMatchesListsAtMostFiveOtherCounterpartiesAndWritesNothing() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        rows.add(bookedFrom(ENERGY_IBAN, -100, "Example Energy", "source", "SRC"));
        rows.add(bookedFrom(ENERGY_IBAN, -101, "Example Energy", "same name", "SAME"));
        for (int i = 1; i <= 7; i++) {
            rows.add(bookedFrom(ENERGY_IBAN, -100 - i, "Example Energy Branch " + (i % 6), "branch " + i, "B" + i));
        }
        rows.add(bookedFrom(OTHER_IBAN, -300, "Example Telecom", "other iban", "OTH"));
        deliver(everyday, rows.toArray(DeliveredTransaction[]::new));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), energy);
        long rulesBefore = ruleCount();
        long setBefore = ruleColumnsSet();

        CategoryService.Caught caught = categories.countCaught(offerOf(txId("SRC")).toInput(), txId("SRC"));

        assertThat(caught.count()).isEqualTo(8);
        assertThat(caught.counterparties()).hasSize(5).doesNotHaveDuplicates().doesNotContain("Example Energy", "Example Telecom");
        assertThat(ruleCount()).isEqualTo(rulesBefore);
        assertThat(ruleColumnsSet()).isEqualTo(setBefore);
    }

    @Test
    void anEditedOfferIsRecountedWithItsNewValuesAndRefusedWhenBlankTooBroadOrNotMatchingTheSource() {
        deliver(everyday,
                bookedFrom(null, -100, "Corner Grocery", "source", "SRC"),
                bookedFrom(null, -101, "Corner Grocery Express", "next", "N1"),
                bookedFrom(null, -102, "Example Gym", "gym", "N2"),
                bookedFrom(null, -103, "PIN BETALING 77", "pin", "N3"));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);
        long rulesBefore = ruleCount();

        CategoryService.RuleInput wider = new CategoryService.RuleInput("Corner", null, null, null, null, null, groceries);
        assertThat(categories.countCaught(wider, txId("SRC")).count()).isEqualTo(1);
        CategoryService.RuleInput incoming = new CategoryService.RuleInput("Corner", null, null, null, null, TransactionFilter.Direction.IN, groceries);
        assertThatThrownBy(() -> categories.countCaught(incoming, txId("SRC"))).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_MATCHING_SOURCE));

        record Bad(String counterparty, String iban, Reason reason) {
        }
        for (Bad bad : List.of(new Bad("", "", Reason.NO_MATCH_FIELD), new Bad("   ", null, Reason.NO_MATCH_FIELD),
                new Bad("Pin", "", Reason.TOO_BROAD), new Bad("BETAALAUTOMAAT 12", null, Reason.TOO_BROAD),
                new Bad("Example Gym", null, Reason.NOT_MATCHING_SOURCE), new Bad(null, "NL10SHOP0000000101", Reason.NOT_MATCHING_SOURCE),
                new Bad(null, "NOT AN IBAN", Reason.IBAN_INVALID))) {
            CategoryService.RuleInput input = new CategoryService.RuleInput(bad.counterparty(), bad.iban(), null, null, null, null, groceries);
            assertThatThrownBy(() -> categories.rememberRule(input, txId("SRC"))).as(bad.toString())
                    .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(bad.reason()));
            assertThatThrownBy(() -> categories.countCaught(input, txId("SRC"))).isInstanceOf(CategoryException.class);
        }
        assertThat(ruleCount()).isEqualTo(rulesBefore);
        assertThat(ruleColumnsSet()).isZero();
        assertThatThrownBy(() -> categories.rememberRule(wider, 999_999)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
    }

    @Test
    void anIbanRuleIsNotTooBroadWhateverTheCounterpartyTextSaysAndAnArchivedCategoryIsRefused() {
        deliver(everyday, bookedFrom(ENERGY_IBAN, -100, "Pin", "source", "SRC"), bookedFrom(ENERGY_IBAN, -101, "Pin", "next", "N1"));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), energy);

        assertThat(categories.countCaught(new CategoryService.RuleInput("Pin", ENERGY_IBAN, null, null, null, null, energy), txId("SRC")).count())
                .isEqualTo(1);
        long archived = categories.add("Archived for offer", null).id();
        categories.archive(archived);
        assertThatThrownBy(() -> categories.rememberRule(new CategoryService.RuleInput(null, ENERGY_IBAN, null, null, null, null, archived), txId("SRC")))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ARCHIVED));
    }

    @Test
    void rememberingARuleSavesItLastAndGivesEveryMatchingInboxRowItsCategoryAndNothingElseChanges() {
        deliver(everyday,
                bookedFrom(null, -1234, "Corner Grocery", "source", "SRC"),
                bookedFrom(null, -500, "Corner Grocery", "caught", "CAUGHT"),
                bookedFrom(null, -600, "Corner Grocery", "other hand", "HAND"),
                bookedFrom(null, -700, "Corner Grocery", "skipped", "SKIP"),
                bookedFrom(null, -800, "Corner Grocery", "ruled elsewhere", "RULED"),
                bookedFrom(null, -900, "Example Gym", "no match", "GYM"),
                bookedFrom(null, 1000, "Corner Grocery", "incoming", "IN"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(pendingFrom(null, -650, "Corner Grocery", "pending row")));
        long earlier = categories.addRule(new CategoryService.RuleInput(null, null, "elsewhere", null, null, null, eatingOut)).id();
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);
        categories.setHand(txId("HAND"), energy);
        categories.skip(txId("SKIP"));
        CategoryService.RuleInput input = offerOf(txId("SRC")).toInput();
        assertThat(categories.countCaught(input, txId("SRC")).count()).isEqualTo(1);

        long caught = categories.rememberRule(input, txId("SRC"));

        assertThat(caught).isEqualTo(1);
        CategoryRule saved = categories.rules().getLast();
        assertThat(saved.counterparty()).isEqualTo("Corner Grocery");
        assertThat(saved.direction()).isEqualTo(TransactionFilter.Direction.OUT);
        assertThat(saved.position()).isGreaterThan(categories.rule(earlier).position());
        assertThat(shown("CAUGHT")).isEqualTo("Groceries|RULE");
        assertThat(categories.assignment(txId("CAUGHT")).ruleId()).isEqualTo(saved.id());
        assertThat(shown("SRC")).isEqualTo("Groceries|HAND");
        assertThat(jdbc.sql("select count(*) from transactions where id = ? and rule_id is null and rule_category_id is null")
                .param(txId("SRC")).query(Long.class).single()).isEqualTo(1);
        assertThat(shown("HAND")).isEqualTo("Energy|HAND");
        assertThat(shown("SKIP")).isEqualTo("-|NONE");
        assertThat(categories.skipped(txId("SKIP"))).isTrue();
        assertThat(shown("RULED")).isEqualTo("Eating out|RULE");
        assertThat(categories.assignment(txId("RULED")).ruleId()).isEqualTo(earlier);
        assertThat(shown("GYM")).isEqualTo("-|NONE");
        assertThat(shown("IN")).isEqualTo("-|NONE");
        assertThat(categories.assignment(txByDescription("pending row")).has()).isFalse();
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactlyInAnyOrder("GYM", "IN");
    }

    @Test
    void theCatchAlsoGivesRowsTheRulesHaveNotLookedAtYetWhatAPassWouldGiveThem() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "source", "SRC"), bookedFrom(null, -500, "Corner Grocery", "unchecked", "NEW"));
        categories.setHand(txId("SRC"), groceries);

        long caught = categories.rememberRule(offerOf(txId("SRC")).toInput(), txId("SRC"));

        assertThat(caught).isEqualTo(1);
        assertThat(shown("NEW")).isEqualTo("Groceries|RULE");
        assertThat(jdbc.sql("select rules_checked from transactions where id = ?").param(txId("NEW")).query(Integer.class).single()).isEqualTo(1);
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("NEW")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aRowSetByHandBetweenTheCountAndTheSaveIsNotOverwritten() {
        deliver(everyday,
                bookedFrom(null, -1234, "Corner Grocery", "source", "SRC"),
                bookedFrom(null, -500, "Corner Grocery", "raced", "RACED"),
                bookedFrom(null, -501, "Corner Grocery", "plain", "PLAIN"));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);
        CategoryService.RuleInput input = offerOf(txId("SRC")).toInput();
        assertThat(categories.countCaught(input, txId("SRC")).count()).isEqualTo(2);
        // The first write transaction of the save adds the rule, the second one writes the catch: the owner chooses just before it begins.
        manager.fireAt = manager.begun + 2;
        manager.beforeBegin = () -> jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, ?)")
                .params(txId("RACED"), energy, "2026-11-15T10:00:00Z").update();

        long caught = categories.rememberRule(input, txId("SRC"));

        assertThat(caught).isEqualTo(1);
        assertThat(shown("RACED")).isEqualTo("Energy|HAND");
        assertThat(jdbc.sql("select count(*) from transactions where id = ? and rule_id is null and rule_category_id is null")
                .param(txId("RACED")).query(Long.class).single()).isEqualTo(1);
        assertThat(shown("PLAIN")).isEqualTo("Groceries|RULE");
    }

    @Test
    void theCatchOfManyRowsIsWrittenInBatchesEachInItsOwnShortTransaction() {
        CategoryService small = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager),
                new TransferService(jdbc, CLOCK, manager), 10);
        List<DeliveredTransaction> rows = new ArrayList<>();
        rows.add(bookedFrom(null, -1, "Corner Grocery", "source", "SRC"));
        for (int i = 0; i < 25; i++) {
            rows.add(bookedFrom(null, -10 - i, "Corner Grocery", "row " + i, "R" + i));
        }
        deliver(everyday, rows.toArray(DeliveredTransaction[]::new));
        small.categoriseNew();
        small.setHand(txId("SRC"), groceries);
        int begunBefore = manager.begun;

        long caught = small.rememberRule(small.offer(txId("SRC")).orElseThrow().toInput(), txId("SRC"));

        assertThat(caught).isEqualTo(25);
        // One transaction for the rule and one per batch of ten rows: 25 rows are three batches.
        assertThat(manager.begun - begunBefore).isEqualTo(4);
        assertThat(manager.commits).isEqualTo(manager.begun);
    }

    @Test
    void aBusinessRowIsNeverCaughtByAPrivateOnlyCategoryRule() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "source", "SRC"));
        deliver(company, bookedFrom(null, -200, "Corner Grocery", "business row", "BIZ"));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);

        assertThat(categories.countCaught(offerOf(txId("SRC")).toInput(), txId("SRC")).count()).isZero();
        assertThat(categories.rememberRule(offerOf(txId("SRC")).toInput(), txId("SRC"))).isZero();
        assertThat(shown("BIZ")).isEqualTo("-|NONE");
    }

    @Test
    void thirtyFictionalInboxRowsShrinkToTenAfterTwoRememberedRules() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            rows.add(bookedFrom(null, -1000 - i, "Corner Grocery", "Card payment " + i, "G" + i));
        }
        for (int i = 1; i <= 8; i++) {
            rows.add(bookedFrom(ENERGY_IBAN, -8000 - i, "Example Energy", "Energy bill " + i, "E" + i));
        }
        for (int i = 1; i <= 3; i++) {
            rows.add(bookedFrom(OTHER_IBAN, -3000 - i, "Example Telecom", "Telecom " + i, "T" + i));
        }
        for (int i = 1; i <= 3; i++) {
            rows.add(bookedFrom("NL53SHOP0000000103", -1500 - i, "Example Gym", "Membership " + i, "Y" + i));
        }
        rows.add(bookedFrom(null, -2501, "Robin Example", "Lunch", "X1"));
        rows.add(bookedFrom(null, -2502, "Robin Example", "Gift", "X2"));
        rows.add(bookedFrom(OTHER_IBAN, -4001, "Example Insurance", "Premium", "Z1"));
        rows.add(bookedFrom(OTHER_IBAN, -4002, "Example Insurance", "Premium", "Z2"));
        deliver(everyday, rows.toArray(DeliveredTransaction[]::new));
        categories.categoriseNew();
        assertThat(transactions.reviewInboxCount()).isEqualTo(30);

        categories.setHand(txId("G1"), groceries);
        RuleOffer groceryOffer = offerOf(txId("G1"));
        assertThat(groceryOffer.counterparty()).isEqualTo("Corner Grocery");
        assertThat(categories.countCaught(groceryOffer.toInput(), txId("G1")).count()).isEqualTo(11);
        assertThat(categories.rememberRule(groceryOffer.toInput(), txId("G1"))).isEqualTo(11);

        categories.setHand(txId("E1"), energy);
        RuleOffer energyOffer = offerOf(txId("E1"));
        assertThat(energyOffer.iban()).isEqualTo(ENERGY_IBAN);
        assertThat(categories.countCaught(energyOffer.toInput(), txId("E1")).count()).isEqualTo(7);
        assertThat(categories.rememberRule(energyOffer.toInput(), txId("E1"))).isEqualTo(7);

        assertThat(transactions.reviewInboxCount()).isEqualTo(10);
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference())
                .allMatch(r -> r.startsWith("T") || r.startsWith("Y") || r.startsWith("X") || r.startsWith("Z"));
        assertThat(categories.rules()).hasSize(2);
    }

    @Test
    void noCounterpartyIbanRuleTextCategoryNameOrAmountOfTheInboxFlowIsWrittenToTheLog() {
        LogCapture log = LogCapture.open();
        try (log) {
            long secret = categories.add("SecretInboxCategory", null).id();
            deliver(everyday, bookedFrom("NL80SHOP0000000102", -98765, "SecretInboxShop", "secretinboxwords", "L1"),
                    bookedFrom("NL80SHOP0000000102", -98766, "SecretInboxShop", "secretinboxwords", "L2"),
                    bookedFrom(null, -98767, "SecretLeftOut", "x", "L3"));
            categories.categoriseNew();
            categories.skip(txId("L3"));
            categories.unskip(txId("L3"));
            categories.setHand(txId("L1"), secret);
            RuleOffer offer = offerOf(txId("L1"));
            categories.countCaught(offer.toInput(), txId("L1"));
            categories.rememberRule(offer.toInput(), txId("L1"));
            assertThatThrownBy(() -> categories.rememberRule(new CategoryService.RuleInput("SecretPin", null, null, null, null, null, secret), txId("L1")))
                    .isInstanceOf(CategoryException.class);
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("SecretInboxShop", "SecretLeftOut", "SecretInboxCategory", "NL80SHOP0000000102", "secretinboxwords",
                "SecretPin", "987.65", "98765");
    }

    // ----- splitting a transaction over several categories (issue #99)

    private static SplitParts.Row part(long category, String amount) {
        return new SplitParts.Row(String.valueOf(category), amount, "");
    }

    private long shopping() {
        return id("Shopping");
    }

    /** A Corner Grocery payment of -100.00 split in three, as the owner would do it. */
    private long splitGrocery() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        long id = txId("S1");
        categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(groceries), "60.00", "food"), part(shopping(), "30.00"),
                part(eatingOut, "")));
        return id;
    }

    private long splitRows() {
        return jdbc.sql("select count(*) from transaction_split").query(Long.class).single()
                + jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single();
    }

    @Test
    void aSplitStoresItsPartsInOrderWithTheAmountItWasMadeForAndTheTransactionKeepsItsAmount() {
        long id = splitGrocery();

        Split split = categories.split(id).orElseThrow();

        assertThat(split.parts()).extracting(Split.Part::amountCents).containsExactly(-6000L, -3000L, -1000L);
        assertThat(split.parts()).extracting(Split.Part::categoryName).containsExactly("Groceries", "Shopping", "Eating out");
        assertThat(split.parts()).extracting(Split.Part::note).containsExactly("food", null, null);
        assertThat(split.parts()).extracting(Split.Part::position).containsExactly(1, 2, 3);
        assertThat(split.madeForCents()).isEqualTo(-10000);
        assertThat(split.needsReview()).isFalse();
        assertThat(transactions.get(id).amount().cents()).isEqualTo(-10000);
        assertThat(categories.split(txId("S1")).isPresent()).isTrue();
    }

    @Test
    void aTransferBetweenOwnAccountsCannotBeSplit() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        long id = txId("S1");
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(id).update();

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.TRANSFER));
        assertThat(categories.split(id)).isEmpty();
    }

    @Test
    void aTransactionWithoutASplitHasNone() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));

        assertThat(categories.split(txId("S1"))).isEmpty();
    }

    @Test
    void afterASplitTheAssignmentIsSplitAndRemovingItBringsBackTheHandChoice() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        long id = txId("S1");
        categories.setHand(id, eatingOut);

        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));

        assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.SPLIT);
        assertThat(categories.assignment(id).has()).isFalse();
        assertThat(categories.assignments(List.of(id)).get(id).how()).isEqualTo(Assignment.How.SPLIT);
        categories.removeSplit(id);
        assertThat(categories.split(id)).isEmpty();
        assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.HAND);
        assertThat(categories.assignment(id).categoryName()).isEqualTo("Eating out");
        assertThat(splitRows()).isZero();
    }

    @Test
    void removingASplitWithoutAHandChoiceBringsBackTheRuleCategory() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        long id = txId("S1");

        categories.setSplit(id, List.of(part(energy, "10.00"), part(shopping(), "")));
        assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.SPLIT);
        categories.categoriseNew();
        categories.removeSplit(id);

        assertThat(shown("S1")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aSplitCanBeEditedAndPartsKeepTheirIdWhileTheirPositionStays() {
        long id = splitGrocery();
        long firstPart = categories.split(id).orElseThrow().parts().getFirst().id();

        categories.setSplit(id, List.of(part(groceries, "70.00"), part(shopping(), "")));

        Split edited = categories.split(id).orElseThrow();
        assertThat(edited.parts()).extracting(Split.Part::amountCents).containsExactly(-7000L, -3000L);
        assertThat(edited.parts().getFirst().id()).isEqualTo(firstPart);
        assertThat(jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void aSplitIsRefusedForAnUnknownArchivedOrOtherScopeCategoryAndAnUnknownTransactionAndNothingIsStored() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        deliver(company, booked(-5000, "Example Client BV", "Costs", "S2"));
        long archived = categories.add("Old", null).id();
        categories.archive(archived);
        long id = txId("S1");

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "50.00"), part(99999, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY));
        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "50.00"), part(archived, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ARCHIVED));
        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "50.00"), part(businessCosts, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT));
        assertThatThrownBy(() -> categories.setSplit(txId("S2"), List.of(part(groceries, "25.00"), part(businessCosts, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT));
        assertThatThrownBy(() -> categories.setSplit(987654, List.of(part(groceries, "50.00"), part(energy, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "50.00"), part(energy, "60.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.SPLIT_SUM_OVER));
        assertThat(splitRows()).isZero();
    }

    @Test
    void aRefusedEditLeavesTheEarlierSplitAsItWas() {
        long id = splitGrocery();

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "10.00"), part(energy, "10.00"))))
                .isInstanceOf(CategoryException.class);

        assertThat(categories.split(id).orElseThrow().parts()).extracting(Split.Part::amountCents).containsExactly(-6000L, -3000L, -1000L);
    }

    @Test
    void anArchivedCategoryAlreadyInTheSplitCanStayWhenTheSplitIsEdited() {
        long id = splitGrocery();
        categories.archive(eatingOut);

        categories.setSplit(id, List.of(part(groceries, "50.00"), part(shopping(), "30.00"), part(eatingOut, "")));

        assertThat(categories.split(id).orElseThrow().parts().getLast().archived()).isTrue();
    }

    @Test
    void aSplitRowIsNotInTheReviewInboxAndIsNotCountedByIt() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"), booked(-500, "Example Gym", "Visit", "S2"));
        categories.categoriseNew();
        assertThat(transactions.reviewInboxCount()).isEqualTo(2);

        categories.setSplit(txId("S1"), List.of(part(groceries, "60.00"), part(shopping(), "")));

        assertThat(transactions.reviewInboxCount()).isEqualTo(1);
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactly("S2");
    }

    @Test
    void applyingTheRulesAndRememberingARuleDoNotChangeASplitRowOrItsParts() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"), booked(-300, "Corner Grocery", "Snack", "S2"));
        long id = txId("S1");
        categories.categoriseNew();
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));
        String partsBefore = jdbc.sql("select * from transaction_split_part order by id").query().listOfRows().toString();

        categories.addRule(byCounterparty("corner grocery", energy));
        ApplyPreview preview = categories.preview();
        assertThat(preview.total()).as("only the plain row would change").isEqualTo(1);
        categories.apply(preview.fingerprint());
        assertThat(shown("S2")).isEqualTo("Energy|RULE");
        categories.setHand(txId("S2"), eatingOut);
        long caught = categories.rememberRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, shopping()), txId("S2"));

        assertThat(caught).isZero();
        // Apply now refreshes the hidden rule columns under a split (issue #352 changes this assertion: they were left as they were); the split,
        // its parts and what shows stay as they are, and the refreshed row was not counted in the preview.
        assertThat(jdbc.sql("select rule_category_id from transactions where id = ?").param(id).query(Long.class).single()).isEqualTo(energy);
        assertThat(jdbc.sql("select rules_checked from transactions where id = ?").param(id).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select * from transaction_split_part order by id").query().listOfRows().toString()).isEqualTo(partsBefore);
        assertThat(categories.assignment(id).how()).isEqualTo(Assignment.How.SPLIT);
    }

    @Test
    void theCategoryFilterListsASplitRowOnceUnderEachPartsCategoryAndTheTotalsAddOnlyThatPart() {
        long id = splitGrocery();
        deliver(everyday, booked(-2000, "Example Gym", "Visit", "S2"));

        TransactionFilter groceriesFilter = new TransactionFilter(null, null, null, null, null, null, null, null, groceries);
        assertThat(transactions.search(groceriesFilter, 0).items()).extracting(t -> t.id()).containsExactly(id);
        assertThat(transactions.totals(groceriesFilter).outgoing().cents()).isEqualTo(-6000);
        assertThat(transactions.totals(groceriesFilter).count()).isEqualTo(1);
        TransactionFilter shoppingFilter = new TransactionFilter(null, null, null, null, null, null, null, null, shopping());
        assertThat(transactions.totals(shoppingFilter).outgoing().cents()).isEqualTo(-3000);
        TransactionFilter eatingFilter = new TransactionFilter(null, null, null, null, null, null, null, null, eatingOut);
        assertThat(transactions.totals(eatingFilter).outgoing().cents()).isEqualTo(-1000);
        TransactionFilter none = new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.NO_CATEGORY);
        assertThat(transactions.search(none, 0).items()).extracting(t -> t.reference()).containsExactly("S2");
        assertThat(transactions.totals(none).outgoing().cents()).isEqualTo(-2000);
        assertThat(transactions.totals(TransactionFilter.none()).outgoing().cents()).isEqualTo(-12000);
        assertThat(transactions.search(TransactionFilter.none(), 0).items()).hasSize(2);
    }

    @Test
    void aCategoryUsedTwiceInOneSplitAddsBothPartsAndListsTheRowOnce() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        long id = txId("S1");
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(groceries, "10.00"), part(shopping(), "")));

        TransactionFilter filter = new TransactionFilter(null, null, null, null, null, null, null, null, groceries);

        assertThat(transactions.search(filter, 0).items()).hasSize(1);
        assertThat(transactions.totals(filter).outgoing().cents()).isEqualTo(-7000);
    }

    @Test
    void aSplitOnAnIncomingTransactionAddsItsPartsToTheIncomingTotal() {
        deliver(company, booked(100000, "Example Client BV", "Invoice", "S3"));
        long id = txId("S3");
        categories.setSplit(id, List.of(part(income, "400.00"), part(categories.add("Other income", null).id(), "")));

        TransactionFilter filter = new TransactionFilter(null, null, null, null, null, null, null, null, income);

        assertThat(transactions.totals(filter).incoming().cents()).isEqualTo(40000);
        assertThat(transactions.totals(filter).outgoing().cents()).isZero();
    }

    @Test
    void aPendingSplitPartIsCountedButNotAdded() {
        DeliveredTransaction pending = new DeliveredTransaction(DAY, null, -10000, "EUR", "Corner Grocery", null, "pending shop",
                TransactionStatus.PENDING, "P1", "raw");
        transactions.deliverFromBank(everyday.id(), List.of(pending), null);
        long id = txId("P1");
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));

        TransactionFilter filter = new TransactionFilter(null, null, null, null, null, null, null, null, groceries);

        assertThat(transactions.totals(filter).count()).isEqualTo(1);
        assertThat(transactions.totals(filter).pendingCount()).isEqualTo(1);
        assertThat(transactions.totals(filter).outgoing().cents()).isZero();
    }

    @Test
    void deliveringTheSameBatchAgainLeavesTheSplitAndItsPartsUnchanged() {
        long id = splitGrocery();
        String before = jdbc.sql("select * from transaction_split_part order by id").query().listOfRows().toString()
                + jdbc.sql("select * from transaction_split").query().listOfRows();

        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        categories.categoriseNew();

        assertThat(jdbc.sql("select * from transaction_split_part order by id").query().listOfRows().toString()
                + jdbc.sql("select * from transaction_split").query().listOfRows()).isEqualTo(before);
        assertThat(categories.split(id).orElseThrow().needsReview()).isFalse();
    }

    @Test
    void aPendingSplitRowTheBankNoLongerReportsIsKeptAndMarkedNotDeleted() {
        DeliveredTransaction pending = new DeliveredTransaction(DAY, null, -10000, "EUR", "Corner Grocery", null, "pending shop",
                TransactionStatus.PENDING, "P1", "raw");
        transactions.deliverFromBank(everyday.id(), List.of(pending), null);
        long id = txId("P1");
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));

        var report = transactions.deliverFromBank(everyday.id(), List.of(), null);

        assertThat(report.pendingRemoved()).isZero();
        assertThat(report.pendingKept()).isEqualTo(1);
        assertThat(transactions.get(id).noLongerReported()).isTrue();
        assertThat(categories.split(id)).isPresent();
    }

    @Test
    void whenTheBankChangesTheAmountTheSplitIsFlaggedNotAdjustedAndSavingItAgainClearsTheFlag() {
        DeliveredTransaction pending = new DeliveredTransaction(DAY, null, -10000, "EUR", "Corner Grocery", null, "shop", TransactionStatus.PENDING,
                "P1", "raw");
        transactions.deliverFromBank(everyday.id(), List.of(pending), null);
        long id = txId("P1");
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));
        assertThat(categories.split(id).orElseThrow().needsReview()).isFalse();

        DeliveredTransaction booked = new DeliveredTransaction(DAY, null, -10050, "EUR", "Corner Grocery", null, "shop", TransactionStatus.BOOKED,
                "P1", "raw");
        transactions.deliverFromBank(everyday.id(), List.of(booked), null);

        Split flagged = categories.split(id).orElseThrow();
        assertThat(flagged.needsReview()).isTrue();
        assertThat(flagged.madeForCents()).isEqualTo(-10000);
        assertThat(flagged.parts()).extracting(Split.Part::amountCents).containsExactly(-6000L, -4000L);
        assertThat(categories.assignment(id).splitNeedsReview()).isTrue();
        assertThat(categories.assignments(List.of(id)).get(id).splitNeedsReview()).isTrue();

        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));

        Split saved = categories.split(id).orElseThrow();
        assertThat(saved.needsReview()).isFalse();
        assertThat(saved.parts()).extracting(Split.Part::amountCents).containsExactly(-6000L, -4050L);
        assertThat(categories.assignment(id).splitNeedsReview()).isFalse();
    }

    @Test
    void theSplitsThatNeedReviewAreTheOnesWhoseAmountChangedNewestFirstAndSavingAgainTakesThemOut() {
        DeliveredTransaction first = new DeliveredTransaction(DAY, null, -10000, "EUR", "Corner Grocery", null, "shop", TransactionStatus.PENDING, "P1", "raw");
        DeliveredTransaction second = new DeliveredTransaction(DAY.plusDays(1), null, -5000, "EUR", "Example Gym", null, "visit", TransactionStatus.PENDING,
                "P2", "raw");
        transactions.deliverFromBank(everyday.id(), List.of(first, second), null);
        long one = txId("P1");
        long two = txId("P2");
        categories.setSplit(one, List.of(part(groceries, "60.00"), part(shopping(), "")));
        categories.setSplit(two, List.of(part(groceries, "20.00"), part(shopping(), "")));
        assertThat(categories.splitsNeedingReview()).isEmpty();
        assertThat(categories.splitReviewCount()).isZero();

        transactions.deliverFromBank(everyday.id(), List.of(
                new DeliveredTransaction(DAY, null, -10050, "EUR", "Corner Grocery", null, "shop", TransactionStatus.BOOKED, "P1", "raw"),
                new DeliveredTransaction(DAY.plusDays(1), null, -5500, "EUR", "Example Gym", null, "visit", TransactionStatus.BOOKED, "P2", "raw")), null);

        var flagged = categories.splitsNeedingReview();
        assertThat(flagged).extracting(CategoryService.SplitReviewRow::transactionId).containsExactly(two, one);
        assertThat(flagged.get(1).madeForCents()).isEqualTo(-10000);
        assertThat(flagged.get(1).currentCents()).isEqualTo(-10050);
        assertThat(flagged.get(1).counterparty()).isEqualTo("Corner Grocery");
        assertThat(flagged.get(1).accountName()).isEqualTo(everyday.name());
        assertThat(categories.splitReviewCount()).isEqualTo(2);

        categories.setSplit(one, List.of(part(groceries, "60.00"), part(shopping(), "")));
        assertThat(categories.splitsNeedingReview()).extracting(CategoryService.SplitReviewRow::transactionId).containsExactly(two);
        categories.removeSplit(two);
        assertThat(categories.splitsNeedingReview()).isEmpty();
    }

    @Test
    void aSplitOnATransactionThatIsNoLongerReportedIsNotListedNorCounted() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Shop", "NR1"));
        long id = txId("NR1");
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(shopping(), "")));
        jdbc.sql("update transactions set amount_cents = -10050 where id = ?").param(id).update();
        assertThat(categories.splitReviewCount()).isEqualTo(1);

        jdbc.sql("update transactions set no_longer_reported_at = '2026-10-01T00:00:00Z' where id = ?").param(id).update();

        assertThat(categories.splitsNeedingReview()).isEmpty();
        assertThat(categories.splitReviewCount()).isZero();
        assertThat(transactions.splitMismatches(everyday.id())).isZero();
    }

    @Test
    void removingASplitClearsTheReviewFlagWithItAndAnotherTransactionIsUntouched() {
        long id = splitGrocery();
        deliver(everyday, booked(-500, "Example Gym", "Visit", "S2"));
        long other = txId("S2");
        categories.setHand(other, eatingOut);

        categories.removeSplit(id);

        assertThat(categories.split(id)).isEmpty();
        assertThat(categories.assignment(other).how()).isEqualTo(Assignment.How.HAND);
        assertThatThrownBy(() -> categories.removeSplit(987654)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NOT_FOUND));
    }

    @Test
    void aCategoryUsedOnlyByASplitPartIsInUseCannotBeDeletedAndMergingMovesThePart() {
        long id = splitGrocery();
        long shop = categories.add("Household", null).id();

        assertThat(categories.usage(shopping()).bySplit()).isEqualTo(1);
        assertThat(categories.usage(shopping()).unused()).isFalse();
        assertThatThrownBy(() -> categories.delete(shopping())).isInstanceOfSatisfying(CategoryException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.IN_USE);
            assertThat(e.count()).isEqualTo(1);
        });

        categories.merge(shopping(), shop);

        assertThat(categories.split(id).orElseThrow().parts()).extracting(Split.Part::categoryName).containsExactly("Groceries", "Household", "Eating out");
        assertThat(categories.usage(shop).bySplit()).isEqualTo(1);
        assertThat(categories.categories()).extracting(Category::name).doesNotContain("Shopping");
    }

    // ----- issue #194: a fixed cost may carry a category

    private void fixedCostIn(long category) {
        jdbc.sql("insert into fixed_cost (name, scope, amount_cents, rhythm, first_due, created_at, category_id) values "
                + "('Example Telecom', 'private', 2500, 'monthly', '2026-01-05', '2026-01-01T10:00:00Z', ?)").param(category).update();
    }

    @Test
    void aCategoryUsedOnlyByAFixedCostIsInUseCannotBeDeletedAndCountsInTheUsage() {
        long phone = categories.add("Phone", Scope.PRIVATE).id();
        fixedCostIn(phone);

        assertThat(categories.usage(phone).fixedCosts()).isEqualTo(1);
        assertThat(categories.usage(phone).unused()).isFalse();
        assertThat(categories.usage(phone).total()).isEqualTo(1);
        assertThatThrownBy(() -> categories.delete(phone)).isInstanceOfSatisfying(CategoryException.class, e -> {
            assertThat(e.reason()).isEqualTo(Reason.IN_USE);
            assertThat(e.count()).isEqualTo(1);
        });
        assertThat(categories.categories()).extracting(Category::name).contains("Phone");
    }

    @Test
    void mergingMovesTheFixedCostsOfTheCategoryAndArchivingIsNotBlockedByOne() {
        long phone = categories.add("Phone", Scope.PRIVATE).id();
        long internet = categories.add("Internet", Scope.PRIVATE).id();
        fixedCostIn(phone);

        categories.archive(phone);
        assertThat(categories.category(phone).archived()).as("a fixed cost does not block archiving").isTrue();
        categories.unarchive(phone);

        categories.merge(phone, internet);

        assertThat(jdbc.sql("select category_id from fixed_cost").query(Long.class).single()).isEqualTo(internet);
        assertThat(categories.usage(internet).fixedCosts()).isEqualTo(1);
        assertThat(categories.categories()).extracting(Category::name).doesNotContain("Phone");
    }

    @Test
    void archivingACategoryOfASplitPartIsAllowedAndThePartKeepsShowingIt() {
        long id = splitGrocery();

        categories.archive(shopping());

        Split.Part part = categories.split(id).orElseThrow().parts().get(1);
        assertThat(part.archived()).isTrue();
        assertThat(part.categoryName()).isEqualTo("Shopping");
    }

    @Test
    void noAmountNoteOrCategoryNameIsWrittenToTheLogWhileSplittingEditingOrRemoving() {
        LogCapture log = LogCapture.open();
        try (log) {
            long secret = categories.add("SecretSplitCategory", null).id();
            deliver(everyday, booked(-98765, "SecretSplitShop", "secretsplitwords", "L1"));
            long id = txId("L1");
            categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(secret), "500.55", "SecretSplitNote"), part(groceries, "")));
            categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(secret), "400.00", "SecretSplitNote"), part(groceries, "")));
            assertThatThrownBy(() -> categories.setSplit(id, List.of(part(secret, "1.00"), part(groceries, "2.00"))))
                    .isInstanceOf(CategoryException.class);
            categories.removeSplit(id);
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("SecretSplitShop", "SecretSplitCategory", "secretsplitwords", "SecretSplitNote", "987.65", "98765",
                "500.55", "50055");
    }

    // ----- a repaired cut-off counterparty name (#113)

    /** Every table of what the owner entered, as text: it must not change when a name is repaired. */
    private String ownerEntries() {
        return String.join("\n",
                jdbc.sql("select 'cat ' || transaction_id || ' ' || category_id from transaction_category order by 1").query(String.class).list())
                + String.join("\n", jdbc.sql("select 'rule ' || id || ' ' || coalesce(counterparty, '') || ' ' || category_id from category_rule order by 1")
                        .query(String.class).list())
                + String.join("\n", jdbc.sql("select 'note ' || transaction_id || ' ' || note from transaction_note order by 1").query(String.class).list())
                + String.join("\n", jdbc.sql("select 'split ' || transaction_id from transaction_split order by 1").query(String.class).list());
    }

    private void cutOffAndFull() {
        deliver(everyday, booked(-1500, "Example Gy", "Membership", "C1"), booked(-1500, "Example Gym", "Membership", "C2"));
    }

    @Test
    void aRuleOnTheLongNameAlsoCategorisesAnOlderRowWithoutACategoryThatWasCutOff() {
        deliver(everyday, booked(-1500, "Example Gy", "Membership", "C1"));
        categories.categoriseNew();
        categories.addRule(byCounterparty("example gym", eatingOut));
        assertThat(categories.categoriseNew()).isZero();
        assertThat(shown("C1")).isEqualTo("-|NONE");
        deliver(everyday, booked(-1500, "Example Gym", "Membership", "C2"));
        String before = ownerEntries();

        assertThat(new CleaningService(jdbc, manager).rederive()).isEqualTo(1);
        categories.categoriseNew();

        assertThat(shown("C1")).isEqualTo("Eating out|RULE");
        assertThat(ownerEntries()).isEqualTo(before);
    }

    @Test
    void aRepairedRowWithARuleCategoryIsLookedAtAgainAndTheFirstMatchingRuleStillWins() {
        categories.addRule(byCounterparty("example gy", groceries));
        cutOffAndFull();
        categories.categoriseNew();
        categories.addRule(byCounterparty("example gym", eatingOut));
        assertThat(shown("C1")).isEqualTo("Groceries|RULE");

        new CleaningService(jdbc, manager).rederive();
        categories.categoriseNew();

        assertThat(shown("C1")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aRepairedRowWithAHandChoiceKeepsItAndItsRuleColumnsAreWorkedOutAgain() {
        categories.addRule(byCounterparty("example gym", eatingOut));
        cutOffAndFull();
        categories.categoriseNew();
        categories.setHand(txId("C1"), groceries);
        String before = ownerEntries();

        new CleaningService(jdbc, manager).rederive();

        assertThat(checked("C1")).as("the rule result under the hand choice is out of date").isZero();
        categories.categoriseNew();
        assertThat(shown("C1")).isEqualTo("Groceries|HAND");
        assertThat(ruleColumns("C1")).isEqualTo("1|" + eatingOut + "|" + jdbc.sql("select id from category_rule").query(Long.class).single());
        assertThat(ownerEntries()).isEqualTo(before);
    }

    @Test
    void aRepairedRowWithASplitKeepsItAndItsRuleColumnsAreWorkedOutAgain() {
        cutOffAndFull();
        categories.categoriseNew();
        categories.setSplit(txId("C1"), List.of(part(groceries, "10.00"), part(eatingOut, "")));
        String before = ownerEntries();

        new CleaningService(jdbc, manager).rederive();

        assertThat(checked("C1")).isZero();
        assertThat(jdbc.sql("select clean_counterparty from transactions where reference = 'C1'").query(String.class).single())
                .isEqualTo("Example Gym");
        categories.categoriseNew();
        assertThat(checked("C1")).isEqualTo(1);
        assertThat(ownerEntries()).isEqualTo(before);
    }

    // ----- a field the rules read changes: the rule result is derived data and is worked out again (#143)

    private int checked(String reference) {
        return jdbc.sql("select rules_checked from transactions where reference = ?").param(reference).query(Integer.class).single();
    }

    /** What a pass must leave alone on a protected row: its check flag and its rule columns. */
    private String ruleColumns(String... references) {
        return String.join(";", jdbc.sql("select reference || ':' || rules_checked || ':' || coalesce(rule_category_id, '-') || ':' || coalesce(rule_id, '-') "
                + "from transactions where reference in (" + "?,".repeat(references.length - 1) + "?) order by reference")
                .params((Object[]) references).query(String.class).list());
    }

    private DeliveredTransaction bookedAt(LocalDate date, String iban, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, iban, description, TransactionStatus.BOOKED, reference, "raw");
    }

    @Test
    void aChangedCounterpartyDescriptionOrIbanSetsARuleRowBackAndTheRulesGiveItTheCategoryOfNow() {
        categories.addRule(new CategoryService.RuleInput(null, null, "premium", null, null, null, eatingOut));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.addRule(new CategoryService.RuleInput(null, "NL53SHOP0000000103", null, null, null, null, energy));
        deliver(everyday, booked(-1234, "Corner Grocery", "Weekly shop", "A1"), booked(-1234, "Corner Grocery", "Weekly shop", "A2"),
                booked(-1234, "Corner Grocery", "Weekly shop", "A3"));
        categories.categoriseNew();
        assertThat(checked("A1")).isEqualTo(1);

        deliver(everyday, booked(-1234, "Example Landlord", "Weekly shop", "A1"), booked(-1234, "Corner Grocery", "Premium shop", "A2"),
                bookedFrom("NL53SHOP0000000103", -1234, "Corner Grocery", "Weekly shop", "A3"));

        assertThat(checked("A1")).isZero();
        assertThat(checked("A2")).isZero();
        assertThat(checked("A3")).isZero();
        assertThat(shown("A1")).as("the old result stays shown until the rules have looked again").isEqualTo("Groceries|RULE");
        categories.categoriseNew();
        assertThat(shown("A1")).isEqualTo("-|NONE");
        assertThat(shown("A2")).isEqualTo("Eating out|RULE");
        assertThat(shown("A3")).isEqualTo("Groceries|RULE");
    }

    @Test
    void anIbanThatAppearsOnARowWithoutOneSetsItBackAndARowWithoutACategoryGetsOneWhenARuleMatchesNow() {
        categories.addRule(new CategoryService.RuleInput(null, "NL80SHOP0000000102", null, null, null, null, energy));
        deliver(everyday, bookedFrom(null, -1234, "Example Energy", "Bill", "B1"), bookedFrom("NL10SHOP0000000101", -1234, "Example Gym", "Plan", "B2"));
        categories.categoriseNew();
        assertThat(shown("B1")).isEqualTo("-|NONE");
        assertThat(shown("B2")).isEqualTo("-|NONE");

        deliver(everyday, bookedFrom("NL80SHOP0000000102", -1234, "Example Energy", "Bill", "B1"));
        assertThat(checked("B1")).isZero();
        assertThat(checked("B2")).isEqualTo(1);
        categories.categoriseNew();

        assertThat(shown("B1")).isEqualTo("Energy|RULE");
    }

    @Test
    void aChangeOfDirectionSetsARowBackAndAChangeOfSizeOnTheSameSideDoesNot() {
        categories.addRule(new CategoryService.RuleInput("example gym", null, null, null, null, TransactionFilter.Direction.OUT, eatingOut));
        deliver(everyday, booked(-1234, "Example Gym", "Plan", "D1"), booked(-1234, "Example Gym", "Plan", "D2"), booked(-1234, "Example Gym", "Plan", "D3"));
        categories.categoriseNew();
        assertThat(shown("D1")).isEqualTo("Eating out|RULE");

        deliver(everyday, booked(1234, "Example Gym", "Plan", "D1"), booked(-10000, "Example Gym", "Plan", "D2"), booked(0, "Example Gym", "Plan", "D3"));

        assertThat(checked("D1")).as("out to in").isZero();
        assertThat(checked("D2")).as("-12.34 to -100.00").isEqualTo(1);
        assertThat(checked("D3")).as("out to zero, which has no direction").isZero();
        categories.categoriseNew();
        assertThat(shown("D1")).isEqualTo("-|NONE");
        assertThat(shown("D2")).isEqualTo("Eating out|RULE");
    }

    @Test
    void aChangeOnlyInDatesStatusOrRawLeavesTheRulesAlone() {
        categories.addRule(byCounterparty("example gym", eatingOut));
        deliver(everyday, new DeliveredTransaction(DAY, null, -1234, "EUR", "Example Gym", "NL10SHOP0000000101", "Plan",
                TransactionStatus.PENDING, "S1", "raw"), bookedAt(DAY, "NL10SHOP0000000101", -1234, "Example Gym", "Plan", "S2"));
        categories.categoriseNew();

        deliver(everyday, bookedAt(DAY, "NL10SHOP0000000101", -1234, "Example Gym", "Plan", "S1"),
                new DeliveredTransaction(DAY.plusDays(2), DAY.plusDays(3), -1234, "EUR", "Example Gym", "NL10SHOP0000000101", "Plan",
                        TransactionStatus.BOOKED, "S2", "other raw"));

        assertThat(checked("S1")).isEqualTo(1);
        assertThat(checked("S2")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transactions where booking_date <> ? or raw = 'other raw'").param(DAY.toString()).query(Integer.class)
                .single()).as("the rows did change").isEqualTo(1);
    }

    @Test
    void aPendingRowTakenOverByABookedRowWithAnotherDescriptionTextIsSetBack() {
        categories.addRule(byCounterparty("example gym", eatingOut));
        deliver(everyday, pendingFrom("NL10SHOP0000000101", -1234, "Example Gym", "monthly plan"));
        categories.categoriseNew();
        assertThat(jdbc.sql("select rules_checked from transactions").query(Integer.class).single()).isEqualTo(1);

        deliver(everyday, bookedFrom("NL10SHOP0000000101", -1234, "Example Gym", "MONTHLY PLAN", "T1"));

        assertThat(jdbc.sql("select count(*) from transactions").query(Integer.class).single()).isEqualTo(1);
        assertThat(checked("T1")).isZero();
    }

    /** One row of each kind of choice of the owner, all with a rule result, and a row that is only a rule result. */
    private void protectedRows() {
        categories.addRule(byCounterparty("example gy", groceries));
        deliver(everyday, booked(-1500, "Example Gy", "Membership", "H1"), booked(-1500, "Example Gy", "Membership", "H2"),
                booked(-1500, "Example Gy", "Membership", "H3"), booked(-1500, "Example Gy", "Membership", "H4"));
        categories.categoriseNew();
        categories.setHand(txId("H1"), eatingOut);
        categories.setNone(txId("H2"));
        categories.setSplit(txId("H3"), List.of(part(groceries, "10.00"), part(eatingOut, "")));
    }

    @Test
    void aRowWithANoCategoryMarkIsNeverSetBackButAHandChoiceOrASplitHasItsRuleColumnsRefreshedOnADelivery() {
        protectedRows();
        String marked = ruleColumns("H2");
        categories.addRule(byCounterparty("example landlord", energy));
        String entries = ownerEntries();
        String splitState = splitState();
        long marks = jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single();

        deliver(everyday, booked(-1500, "Example Landlord", "Other text", "H1"), booked(-1500, "Example Landlord", "Other text", "H2"),
                booked(-1500, "Example Landlord", "Other text", "H3"), booked(-1500, "Example Landlord", "Other text", "H4"));
        assertThat(checked("H1")).isZero();
        assertThat(checked("H3")).isZero();
        assertThat(checked("H4")).isZero();
        categories.categoriseNew();

        assertThat(ruleColumns("H2")).isEqualTo(marked);
        assertThat(ruleColumns("H1")).startsWith("1|" + energy + "|");
        assertThat(ruleColumns("H3")).startsWith("1|" + energy + "|");
        assertThat(shown("H4")).isEqualTo("Energy|RULE");
        assertThat(ownerEntries()).isEqualTo(entries);
        assertThat(splitState()).isEqualTo(splitState);
        assertThat(jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single()).isEqualTo(marks);
        assertThat(shown("H1")).isEqualTo("Eating out|HAND");
        assertThat(shown("H2")).isEqualTo("-|NONE_BY_HAND");
    }

    @Test
    void aDeliveryThatChangesOnlyDatesOrTextTheRulesDoNotReadSetsNothingBackOnAHandOrSplitRow() {
        protectedRows();
        jdbc.sql("update transactions set booking_date = '2000-01-01' where reference in ('H1', 'H3')").update();
        String before = ruleColumns("H1", "H3");

        deliver(everyday, booked(-1500, "Example Gy", "Membership", "H1"), booked(-1500, "Example Gy", "Membership", "H3"));

        assertThat(jdbc.sql("select count(*) from transactions where reference in ('H1', 'H3') and booking_date <> '2000-01-01'")
                .query(Long.class).single()).as("the delivery did change the stored date").isEqualTo(2);
        assertThat(ruleColumns("H1", "H3")).isEqualTo(before);
    }

    private String splitState() {
        return String.join(";", jdbc.sql("select transaction_id || ':' || amount_cents from transaction_split order by 1").query(String.class).list())
                + "|" + String.join(";", jdbc.sql("select transaction_id || ':' || position || ':' || category_id || ':' || amount_cents || ':' || coalesce(note, '') "
                + "from transaction_split_part order by 1").query(String.class).list());
    }

    @Test
    void aRowWithAHandChoiceOrASplitHasItsRuleColumnsWorkedOutAgainWhenTheCleanTextIsDerivedAgain() {
        protectedRows();
        String marked = ruleColumns("H2");
        String entries = ownerEntries();
        jdbc.sql("update transactions set clean_version = 0, clean_counterparty = 'stale', clean_description = 'stale'").update();

        new CleaningService(jdbc, manager).rederive();

        assertThat(jdbc.sql("select clean_counterparty from transactions where reference = 'H1'").query(String.class).single()).isEqualTo("Example Gy");
        assertThat(ruleColumns("H2")).isEqualTo(marked);
        assertThat(checked("H1")).isZero();
        assertThat(checked("H3")).isZero();
        assertThat(checked("H4")).isZero();
        assertThat(ownerEntries()).isEqualTo(entries);
    }

    /** A Spanish card text got its shop only later: a rule on the words of the description is what gave such a row its category until then. */
    @Test
    void aRuleOnTheWordsOfASpanishTextStillMatchesOnceTheShopIsReadFromIt() {
        categories.addRule(new CategoryService.RuleInput(null, null, "corner grocery", null, null, null, groceries));
        deliver(everyday, booked(-1500, "", "COMPRA EN CORNER GROCERY, EXAMPLETOWN, TARJ. :*123456", "ES1"));
        jdbc.sql("update transactions set clean_version = 1, clean_counterparty = null, clean_description = description, rules_checked = 1, rule_category_id = ? where reference = 'ES1'")
                .param(groceries).update();

        new CleaningService(jdbc, manager).rederive();
        categories.categoriseNew();

        assertThat(jdbc.sql("select clean_counterparty from transactions where reference = 'ES1'").query(String.class).single()).isEqualTo("CORNER GROCERY");
        assertThat(jdbc.sql("select rule_category_id from transactions where reference = 'ES1'").query(Long.class).single()).isEqualTo(groceries);
    }

    @Test
    void aSplitRemovedAfterItsCounterpartyChangedShowsWhatTheRulesGiveNowAndIsInTheInbox() {
        categories.addRule(byCounterparty("example gym", eatingOut));
        deliver(everyday, booked(-1500, "Example Gym", "Membership", "X1"), booked(-1500, "Example Gym", "Membership", "X2"));
        categories.categoriseNew();
        categories.setSplit(txId("X1"), List.of(part(groceries, "10.00"), part(eatingOut, "")));
        categories.setSplit(txId("X2"), List.of(part(groceries, "10.00"), part(eatingOut, "")));
        jdbc.sql("insert into transaction_review_skip (transaction_id, set_at) values (?, ?)").params(txId("X2"), "2026-01-01T00:00:00Z").update();

        deliver(everyday, booked(-1500, "Example Landlord", "Rent", "X1"), booked(-1500, "Example Landlord", "Rent", "X2"));
        categories.categoriseNew();
        categories.removeSplit(txId("X1"));
        categories.removeSplit(txId("X2"));

        assertThat(shown("X1")).isEqualTo("-|NONE");
        assertThat(shown("X2")).isEqualTo("-|NONE");
        assertThat(jdbc.sql("select count(*) from transactions t where " + TransactionService.REVIEW_INBOX_WHERE + " and t.reference = 'X1'")
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transactions t where " + TransactionService.REVIEW_INBOX_WHERE + " and t.reference = 'X2'")
                .query(Long.class).single()).as("left uncategorised").isZero();
    }

    @Test
    void aHandRowWhoseRuleNoLongerMatchesDropsOutOfTheRuleCounts() {
        long gymRule = categories.addRule(byCounterparty("example gym", eatingOut)).id();
        deliver(everyday, booked(-1500, "Example Gym", "Membership", "Y1"));
        categories.categoriseNew();
        categories.setHand(txId("Y1"), groceries);
        // The rule result sits under the hand choice: it is hidden, so it counts for nothing (issue #351 changes these two lines from 1 to 0).
        assertThat(categories.usage(eatingOut).byRule()).isZero();
        assertThat(categories.setBy(gymRule)).isZero();

        deliver(everyday, booked(-1500, "Example Landlord", "Rent", "Y1"));
        categories.categoriseNew();

        assertThat(categories.usage(eatingOut).byRule()).isZero();
        assertThat(categories.setBy(gymRule)).isZero();
        assertThat(ruleColumns("Y1")).isEqualTo("1|-|-");
        assertThat(shown("Y1")).isEqualTo("Groceries|HAND");
    }

    @Test
    void aRowWithANoCategoryMarkIsNeverSetBackWhenACutOffNameIsRepaired() {
        categories.addRule(byCounterparty("example gy", groceries));
        cutOffAndFull();
        categories.categoriseNew();
        categories.setNone(txId("C1"));
        String before = ruleColumns("C1");

        new CleaningService(jdbc, manager).rederive();

        assertThat(jdbc.sql("select clean_counterparty from transactions where reference = 'C1'").query(String.class).single()).isEqualTo("Example Gym");
        assertThat(ruleColumns("C1")).isEqualTo(before);
        assertThat(shown("C1")).isEqualTo("-|NONE_BY_HAND");
    }

    @Test
    void aDerivationThatChangesNothingTheRulesReadLeavesTheRowAloneAndOneThatChangesItSetsItBack() {
        categories.addRule(byCounterparty("example gym", eatingOut));
        deliver(everyday, booked(-1500, "Example Gym", "Membership", "V1"), booked(-1500, "Example Gym", "Membership", "V2"));
        categories.categoriseNew();
        // V1 is at an older version with the clean values the current patterns give; V2 has an out-of-date clean name.
        jdbc.sql("update transactions set clean_version = 0").update();
        jdbc.sql("update transactions set clean_counterparty = 'stale', clean_description = 'Membership' where reference = 'V2'").update();

        assertThat(new CleaningService(jdbc, manager).rederive()).isEqualTo(2);

        assertThat(checked("V1")).isEqualTo(1);
        assertThat(checked("V2")).isZero();
        categories.categoriseNew();
        assertThat(shown("V2")).isEqualTo("Eating out|RULE");
    }

    @Test
    void aRepairedRowThatNoRuleMatchesAnyMoreComesBackInTheInboxUnlessItWasLeftOut() {
        categories.addRule(byCounterparty("example gy", groceries));
        cutOffAndFull();
        categories.categoriseNew();
        assertThat(shown("C1")).isEqualTo("Groceries|RULE");
        categories.deleteRule(categories.rules().getFirst().id());
        categories.addRule(byCounterparty("something else", groceries));
        deliver(everyday, booked(-1500, "Example Gy", "Membership", "C3"), booked(-1500, "Example Gym", "Membership", "C4"));
        categories.categoriseNew();
        categories.skip(txId("C3"));
        // A rule result that came later on a row the owner left out stays out of the inbox; it is set back like any other.
        jdbc.sql("update transactions set rules_checked = 1, rule_category_id = ?, rule_id = ? where reference in ('C1', 'C3')")
                .params(groceries, categories.rules().getFirst().id()).update();

        new CleaningService(jdbc, manager).rederive();
        categories.categoriseNew();

        assertThat(shown("C1")).isEqualTo("-|NONE");
        assertThat(shown("C3")).isEqualTo("-|NONE");
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).contains("C1").doesNotContain("C3");
    }

    @Test
    void onlyACountIsLoggedWhenRowsAreSetBackAndNothingWhenNoneAre() {
        LogCapture log = LogCapture.open();
        try (log) {
            categories.addRule(byCounterparty("secretshop", groceries));
            deliver(everyday, bookedFrom("NL80SHOP0000000102", -98765, "SecretShop", "secretwords", "G1"));
            categories.categoriseNew();
            deliver(everyday, bookedFrom("NL80SHOP0000000102", -98765, "SecretShop", "secretwords", "G1"));
            long quiet = log.list.stream().filter(e -> e.getFormattedMessage().contains("back for the category rules")).count();
            deliver(everyday, bookedFrom("NL80SHOP0000000102", -98765, "SecretShop", "othersecretwords", "G1"));
            categories.categoriseNew();
            jdbc.sql("update transactions set clean_version = 0, clean_counterparty = 'x', clean_description = 'x'").update();
            new CleaningService(jdbc, manager).rederive();
            assertThat(quiet).isZero();
        }

        List<String> lines = log.list.stream().map(ILoggingEvent::getFormattedMessage).filter(m -> m.contains("back for the category rules")).toList();
        assertThat(lines).containsExactly("Set 1 transactions back for the category rules", "Set 1 transactions back for the category rules");
        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("SecretShop", "secretwords", "NL80SHOP", "Groceries", "987", "G1");
    }

    // ----- the write of categoriseNew is bound to the values it read (issue #273, docs/decisions/273-bind-categorise-write.md)

    /** Runs one {@code categoriseNew()} pass; {@code update} runs just before its write transaction begins, as a delivery that changes the row would. */
    private int passWithDeliveryInBetween(String update, Object... params) {
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = () -> jdbc.sql(update).params(params).update();
        return categories.categoriseNew();
    }

    private String ruleColumns(String reference) {
        return jdbc.sql("select rules_checked || '|' || coalesce(rule_category_id, '-') || '|' || coalesce(rule_id, '-') from transactions where id = ?")
                .param(txId(reference)).query(String.class).single();
    }

    @Test
    void aChangedCounterpartyInTheGapStopsTheWriteAndTheNextPassGivesTheCurrentRulesResult() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        long energyRule = categories.addRule(byCounterparty("example energy", energy)).id();

        int written = passWithDeliveryInBetween("update transactions set clean_counterparty = 'Example Energy', counterparty_name = 'Example Energy'");

        assertThat(written).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("Energy|RULE");
        assertThat(categories.assignment(txId("G1")).ruleId()).isEqualTo(energyRule);
    }

    @Test
    void aHandOrSplitRowChangedInTheGapIsNotWrittenAndStaysUnchecked() {
        protectedRows();
        categories.addRule(byCounterparty("example landlord", energy));
        deliver(everyday, booked(-1500, "Example Landlord", "Other text", "H1"), booked(-1500, "Example Landlord", "Other text", "H3"));
        assertThat(checked("H1")).isZero();
        assertThat(checked("H3")).isZero();
        String owner = ownerEntries();

        int written = passWithDeliveryInBetween("update transactions set clean_counterparty = 'Example Energy' where reference in ('H1', 'H3')");

        assertThat(written).isZero();
        assertThat(checked("H1")).isZero();
        assertThat(checked("H3")).isZero();
        assertThat(ownerEntries()).isEqualTo(owner);
    }

    @Test
    void aRefusedWriteKeepsTheOldRuleColumnsOfARowThatWasSetBack() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.addRule(byCounterparty("example energy", energy));
        categories.categoriseNew();
        String before = ruleColumns("G1");
        jdbc.sql("update transactions set rules_checked = 0").update();

        int written = passWithDeliveryInBetween("update transactions set clean_counterparty = 'Example Energy', counterparty_name = 'Example Energy'");

        assertThat(written).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0" + before.substring(1));
    }

    @Test
    void aChangedDescriptionInTheGapStopsTheWrite() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(new CategoryService.RuleInput(null, null, "weekly", null, null, null, groceries));
        categories.addRule(new CategoryService.RuleInput(null, null, "monthly", null, null, null, energy));

        int written = passWithDeliveryInBetween("update transactions set clean_description = 'Monthly bill', description = 'Monthly bill'");

        assertThat(written).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("Energy|RULE");
    }

    @Test
    void aChangedIbanInTheGapStopsTheWriteAndSoDoesAnIbanThatBecomesNull() {
        deliver(everyday, bookedFrom(ENERGY_IBAN, -1234, "Shop", "one", "I1"));
        categories.addRule(new CategoryService.RuleInput(null, ENERGY_IBAN, null, null, null, null, energy));
        categories.addRule(new CategoryService.RuleInput(null, OTHER_IBAN, null, null, null, null, groceries));

        assertThat(passWithDeliveryInBetween("update transactions set clean_counterparty_iban = ?, counterparty_iban = ?", OTHER_IBAN, OTHER_IBAN)).isZero();
        assertThat(ruleColumns("I1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("I1")).isEqualTo("Groceries|RULE");

        jdbc.sql("update transactions set rules_checked = 0").update();
        assertThat(passWithDeliveryInBetween("update transactions set clean_counterparty_iban = null, counterparty_iban = null")).isZero();
        assertThat(ruleColumns("I1")).startsWith("0|");
    }

    @Test
    void aChangedDirectionInTheGapStopsTheWrite() {
        deliver(everyday, bookedFrom(null, -10000, "Example Client BV", "Invoice 12", "D1"));
        categories.addRule(new CategoryService.RuleInput("example client", null, null, null, null, TransactionFilter.Direction.IN, income));

        int written = passWithDeliveryInBetween("update transactions set amount_cents = 10000");

        assertThat(written).isZero();
        assertThat(ruleColumns("D1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("D1")).isEqualTo("Income|RULE");
    }

    @Test
    void aChangeOfAFieldTheRulesDoNotReadInTheGapDoesNotStopTheWrite() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));

        int written = passWithDeliveryInBetween("update transactions set amount_cents = -1200, booking_date = '2026-10-11'");

        assertThat(written).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("Groceries|RULE");
        assertThat(ruleColumns("G1")).startsWith("1|");
    }

    @Test
    void aRowWithNullFieldsAndAZeroAmountThatDoesNotChangeIsStillWritten() {
        deliver(everyday, bookedFrom(null, 0, null, null, "Z1"));
        jdbc.sql("update transactions set clean_counterparty = null, clean_description = null where reference = 'Z1'").update();
        categories.addRule(byCounterparty("corner grocery", groceries));

        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(ruleColumns("Z1")).isEqualTo("1|-|-");
    }

    @Test
    void aRowMarkedNoCategoryIsStillMarkedCheckedWithEmptyRuleColumns() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "N1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        categories.setNone(txId("N1"));
        jdbc.sql("update transactions set rules_checked = 0").update();

        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(ruleColumns("N1")).isEqualTo("1|-|-");
    }

    // ----- the writes of apply, removeHand and rememberRule are bound the same way (issue #344, docs/decisions/344-bind-other-rule-writes.md)

    private static final String DELIVERY_TO_ENERGY = "update transactions set clean_counterparty = 'Example Energy', counterparty_name = 'Example Energy', "
            + "rules_checked = 0 where reference = 'G1'";

    /** A row the rules looked at (no rule matched it), then a rule that would give it Groceries; {@code update} runs just before the apply's write begins. */
    private CategoryService.ApplyResult applyWithDeliveryInBetween(String update, Object... params) {
        String fingerprint = categories.preview().fingerprint();
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = () -> jdbc.sql(update).params(params).update();
        return categories.apply(fingerprint);
    }

    private void aCheckedRowThatTheNextRuleWouldCategorise(DeliveredTransaction row) {
        deliver(everyday, row);
        categories.addRule(byCounterparty("example energy", energy));
        categories.categoriseNew();
        assertThat(ruleColumns(row.reference())).isEqualTo("1|-|-");
    }

    @Test
    void aChangedCounterpartyInTheGapStopsTheWriteOfApplyAndTheResetIsNotLost() {
        aCheckedRowThatTheNextRuleWouldCategorise(bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));

        CategoryService.ApplyResult result = applyWithDeliveryInBetween(DELIVERY_TO_ENERGY);

        assertThat(result.applied()).isTrue();
        assertThat(result.changed()).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("Energy|RULE");
    }

    @Test
    void aChangedDescriptionIbanOrDirectionInTheGapStopsTheWriteOfApply() {
        aCheckedRowThatTheNextRuleWouldCategorise(bookedFrom(ENERGY_IBAN, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));

        assertThat(applyWithDeliveryInBetween("update transactions set clean_description = 'Monthly bill', description = 'Monthly bill', rules_checked = 0")
                .changed()).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");

        jdbc.sql("update transactions set rules_checked = 1").update();
        assertThat(applyWithDeliveryInBetween("update transactions set clean_counterparty_iban = ?, counterparty_iban = ?, rules_checked = 0",
                OTHER_IBAN, OTHER_IBAN).changed()).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");

        jdbc.sql("update transactions set rules_checked = 1").update();
        assertThat(applyWithDeliveryInBetween("update transactions set clean_counterparty_iban = null, counterparty_iban = null, rules_checked = 0")
                .changed()).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");

        jdbc.sql("update transactions set rules_checked = 1").update();
        assertThat(applyWithDeliveryInBetween("update transactions set amount_cents = 1234, rules_checked = 0").changed()).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
    }

    @Test
    void aChangeOfAFieldTheRulesDoNotReadInTheGapDoesNotStopTheWriteOfApply() {
        aCheckedRowThatTheNextRuleWouldCategorise(bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        long groceryRule = categories.addRule(byCounterparty("corner grocery", groceries)).id();

        CategoryService.ApplyResult result = applyWithDeliveryInBetween("update transactions set amount_cents = -1200, booking_date = '2026-10-11'");

        assertThat(result.changed()).isEqualTo(1);
        assertThat(ruleColumns("G1")).isEqualTo("1|" + groceries + "|" + groceryRule);
    }

    @Test
    void aRowReadAtZeroAndChangedInTheGapIsNotWrittenByApplyEither() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");

        CategoryService.ApplyResult result = applyWithDeliveryInBetween(DELIVERY_TO_ENERGY);

        assertThat(result.changed()).isZero();
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
    }

    @Test
    void applyStillWritesARowWithNullFieldsAndAZeroAmountThatDidNotChange() {
        deliver(everyday, bookedFrom(null, 0, "Corner Grocery", null, "Z1"));
        jdbc.sql("update transactions set clean_description = null where reference = 'Z1'").update();
        categories.addRule(byCounterparty("corner grocery", groceries));

        assertThat(categories.apply(categories.preview().fingerprint()).changed()).isEqualTo(1);
        assertThat(shown("Z1")).isEqualTo("Groceries|RULE");
        assertThat(ruleColumns("Z1")).startsWith("1|");
    }

    @Test
    void aCounterpartyChangedBeforeTheRuleWriteOfRemoveHandLeavesTheRowUnchecked() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "Weekly shop", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.addRule(byCounterparty("example energy", energy));
        categories.categoriseNew();
        categories.setHand(txId("G1"), eatingOut);
        // The first write transaction of removeHand deletes the choice, the second one writes the rule result.
        manager.fireAt = manager.begun + 2;
        manager.beforeBegin = () -> jdbc.sql(DELIVERY_TO_ENERGY).update();

        categories.removeHand(txId("G1"));

        assertThat(ruleColumns("G1")).startsWith("0|");
        assertThat(jdbc.sql("select count(*) from transaction_category where transaction_id = ?").param(txId("G1")).query(Long.class).single()).isZero();
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("Energy|RULE");
    }

    @Test
    void removeHandStillWritesTheRuleResultOfARowWithNullFieldsAndAZeroAmount() {
        deliver(everyday, bookedFrom(null, 0, "Corner Grocery", null, "Z1"));
        jdbc.sql("update transactions set clean_description = null where reference = 'Z1'").update();
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.setHand(txId("Z1"), eatingOut);

        categories.removeHand(txId("Z1"));

        assertThat(shown("Z1")).isEqualTo("Groceries|RULE");
        assertThat(ruleColumns("Z1")).startsWith("1|");
    }

    @Test
    void aRowChangedBeforeTheWriteOfRememberRuleIsNotWrittenAndNotCounted() {
        deliver(everyday,
                bookedFrom(null, -1234, "Corner Grocery", "source", "SRC"),
                bookedFrom(null, -500, "Corner Grocery", "raced", "G1"),
                bookedFrom(null, -501, "Corner Grocery", "plain", "PLAIN"));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);
        CategoryService.RuleInput input = offerOf(txId("SRC")).toInput();
        // The first write transaction of the save adds the rule, the second one writes the catch.
        manager.fireAt = manager.begun + 2;
        manager.beforeBegin = () -> jdbc.sql(DELIVERY_TO_ENERGY).update();

        long caught = categories.rememberRule(input, txId("SRC"));

        assertThat(caught).isEqualTo(1);
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(shown("PLAIN")).isEqualTo("Groceries|RULE");
    }

    @Test
    void rememberRuleStillWritesARowWithNullFieldsAndAZeroAmountThatDidNotChange() {
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "source", "SRC"), bookedFrom(null, 0, "Corner Grocery", null, "Z1"));
        jdbc.sql("update transactions set clean_description = null where reference = 'Z1'").update();
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);

        // The offered rule has the direction of its source (out); a rule without one also matches the zero amount.
        assertThat(categories.rememberRule(byCounterparty("corner grocery", groceries), txId("SRC"))).isEqualTo(1);
        assertThat(shown("Z1")).isEqualTo("Groceries|RULE");
    }

    // ----- an account's scope change sends its rows back to the rules (issue #269, docs/decisions/269-rerun-rules-on-scope-change.md)

    private void changeScope(Account account, Scope scope) {
        accounts.update(account.id(), account.name(), scope, account.kind(), account.iban());
    }

    /** What a scope change does in the gap before a write begins: the scope changes and the account's rows are set back, as the account edit does. */
    private Runnable scopeChangeOf(Account account, Scope scope) {
        return () -> {
            jdbc.sql("update account set scope = ? where id = ?").params(scope.code(), account.id()).update();
            jdbc.sql("update transactions set rules_checked = 0 where account_id = ?").param(account.id()).update();
        };
    }

    private String ownersEntries() {
        return String.join(";",
                jdbc.sql("select transaction_id || ':' || category_id from transaction_category order by transaction_id").query(String.class).list())
                + "|" + jdbc.sql("select count(*) from transaction_no_category").query(Long.class).single()
                + "|" + jdbc.sql("select count(*) from transaction_split").query(Long.class).single()
                + "|" + jdbc.sql("select count(*) from transaction_review_skip").query(Long.class).single();
    }

    @Test
    void aScopeChangeSetsTheAccountsRowsBackAndTheRulesGiveThemTheCategoriesOfTheNewScope() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"), bookedFrom(null, -200, "Example Gym", "no category yet", "N1"),
                bookedFrom(null, -300, "Corner Grocery", "chosen", "H1"), bookedFrom(null, -400, "Corner Grocery", "marked", "K1"));
        deliver(company, bookedFrom(null, -500, "Corner Grocery", "other account", "C1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.addRule(byCounterparty("corner grocery", businessCosts));
        categories.addRule(byCounterparty("example gym", businessCosts));
        categories.categoriseNew();
        categories.setHand(txId("H1"), eatingOut);
        categories.setNone(txId("K1"));
        assertThat(shown("G1")).isEqualTo("Groceries|RULE");
        assertThat(ruleColumns("N1")).isEqualTo("1|-|-");
        String entries = ownersEntries();
        String otherAccount = ruleColumns("C1");

        changeScope(everyday, Scope.BUSINESS);

        assertThat(ruleColumns("G1")).startsWith("0|" + groceries + "|");
        assertThat(ruleColumns("N1")).isEqualTo("0|-|-");
        assertThat(ruleColumns("H1")).startsWith("0|");
        assertThat(ruleColumns("K1")).as("a row marked no category keeps its flag and its empty columns").isEqualTo("1|-|-");
        assertThat(ruleColumns("C1")).as("another account is never set back").isEqualTo(otherAccount);
        assertThat(categories.categoriseNew()).isEqualTo(3);
        assertThat(shown("G1")).isEqualTo("Business costs|RULE");
        assertThat(shown("N1")).isEqualTo("Business costs|RULE");
        assertThat(shown("H1")).startsWith("Eating out|");
        assertThat(ruleColumns("H1")).startsWith("1|" + businessCosts + "|");
        assertThat(ruleColumns("K1")).isEqualTo("1|-|-");
        assertThat(ownersEntries()).as("what the owner entered is untouched").isEqualTo(entries);
    }

    @Test
    void aRowThatLosesItsRuleCategoryThroughAScopeChangeIsInTheReviewInboxUnlessLeftOut() {
        deliver(company, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"), bookedFrom(null, -200, "Example Gym", "left out", "G2"));
        categories.addRule(byCounterparty("corner grocery", businessCosts));
        categories.categoriseNew();
        categories.skip(txId("G2"));
        assertThat(inboxCount()).isZero();

        changeScope(company, Scope.PRIVATE);
        categories.categoriseNew();

        assertThat(shown("G1")).isEqualTo("-|NONE");
        assertThat(inboxCount()).isEqualTo(1);
    }

    private long inboxCount() {
        return jdbc.sql("select count(*) from transactions t where " + TransactionService.REVIEW_INBOX_WHERE).query(Long.class).single();
    }

    @Test
    void anEditThatKeepsTheScopeSetsNoRowBack() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        String before = ruleColumns("G1");

        accounts.update(everyday.id(), "Renamed", Scope.PRIVATE, Kind.SAVINGS, "NL51XMPL0000000001");
        accounts.update(everyday.id(), "Renamed", Scope.PRIVATE, Kind.SAVINGS, "");

        assertThat(ruleColumns("G1")).isEqualTo(before);
        assertThat(categories.categoriseNew()).isZero();
    }

    @Test
    void aRefusedAccountFormChangesNeitherTheScopeNorAnyRow() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        String before = ruleColumns("G1");

        assertThatThrownBy(() -> accounts.update(everyday.id(), "Everyday", Scope.BUSINESS, Kind.CURRENT, company.iban()))
                .isInstanceOf(finances.accounts.AccountException.class);

        assertThat(accounts.get(everyday.id()).scope()).isEqualTo(Scope.PRIVATE);
        assertThat(ruleColumns("G1")).isEqualTo(before);
    }

    @Test
    void aScopeChangeBetweenTheReadAndTheWriteOfCategoriseNewLeavesTheRowUncheckedForTheNextPass() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"));
        categories.addRule(byCounterparty("corner grocery", businessCosts));
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        assertThat(categories.categoriseNew()).isZero();

        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("Business costs|RULE");
    }

    @Test
    void aScopeChangeInTheGapStopsTheWriteOfApply() {
        deliver(company, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"));
        categories.categoriseNew();
        categories.addRule(byCounterparty("corner grocery", businessCosts));
        String fingerprint = categories.preview().fingerprint();
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(company, Scope.PRIVATE);

        assertThat(categories.apply(fingerprint).changed()).isZero();

        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("-|NONE");
    }

    @Test
    void aScopeChangeInTheGapRefusesTheHandChoiceOfTheOldScope() {
        deliver(everyday, booked(-100, "Corner Grocery", "one", "H1"));
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        assertThatThrownBy(() -> categories.setHand(txId("H1"), groceries)).isInstanceOf(CategoryException.class)
                .extracting(e -> ((CategoryException) e).reason()).isEqualTo(Reason.SCOPE_CONFLICT);

        assertThat(shown("H1")).isEqualTo("-|NONE");
        assertThat(ownersEntries()).isEqualTo("|0|0|0");
    }

    @Test
    void aScopeChangeInTheGapRefusesTheSplitPartOfTheOldScope() {
        deliver(everyday, booked(-1000, "Corner Grocery", "one", "H1"));
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        assertThatThrownBy(() -> categories.setSplit(txId("H1"), List.of(part(groceries, "5.00"), part(eatingOut, ""))))
                .isInstanceOf(CategoryException.class).extracting(e -> ((CategoryException) e).reason()).isEqualTo(Reason.SCOPE_CONFLICT);

        assertThat(ownersEntries()).isEqualTo("|0|0|0");
        assertThat(jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single()).isZero();
    }

    @Test
    void aScopeChangeInTheGapLeavesTheRowsOfTheOldScopeAloneForTheBulkHandWrites() {
        deliver(everyday, booked(-100, "Corner Grocery", "one", "H1"), booked(-200, "Corner Grocery", "two", "H2"));
        long first = txId("H1");
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        assertThat(categories.setHandForCounterparty(first, List.of(first, txId("H2")), groceries)).isZero();

        assertThat(ownersEntries()).isEqualTo("|0|0|0");
        jdbc.sql("update account set scope = 'private' where id = ?").param(everyday.id()).update();
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        assertThat(categories.acceptSuggestions(java.util.Map.of(first, groceries, txId("H2"), groceries))).isZero();

        assertThat(ownersEntries()).isEqualTo("|0|0|0");
    }

    @Test
    void aCategoryForBothScopesIsStillSetAfterAScopeChangeInTheGap() {
        long both = categories.add("Both scopes", null).id();
        deliver(everyday, booked(-100, "Corner Grocery", "one", "H1"), booked(-200, "Corner Grocery", "two", "H2"));
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        categories.setHand(txId("H1"), both);
        assertThat(categories.setHandForCounterparty(txId("H2"), List.of(txId("H2")), both)).isEqualTo(1);

        assertThat(shown("H1")).isEqualTo("Both scopes|HAND");
        assertThat(shown("H2")).isEqualTo("Both scopes|HAND");
    }

    @Test
    void aScopeChangeInTheGapStopsTheRuleWriteOfRemoveHand() {
        deliver(everyday, bookedFrom(null, -100, "Corner Grocery", "rule row", "G1"));
        categories.addRule(byCounterparty("corner grocery", groceries));
        categories.categoriseNew();
        categories.setHand(txId("G1"), eatingOut);
        manager.fireAt = manager.begun + 2;
        manager.beforeBegin = scopeChangeOf(everyday, Scope.BUSINESS);

        categories.removeHand(txId("G1"));

        assertThat(ruleColumns("G1")).startsWith("0|");
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("G1")).isEqualTo("-|NONE");
    }

    @Test
    void aScopeChangeInTheGapStopsTheWriteOfRememberRuleForThatAccountOnly() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, bookedFrom(null, -1234, "Corner Grocery", "source", "SRC"), bookedFrom(null, -501, "Corner Grocery", "plain", "PLAIN"));
        deliver(savings, bookedFrom(null, -500, "Corner Grocery", "raced", "G1"));
        categories.categoriseNew();
        categories.setHand(txId("SRC"), groceries);
        CategoryService.RuleInput input = byCounterparty("corner grocery", groceries);
        manager.fireAt = manager.begun + 2;
        manager.beforeBegin = scopeChangeOf(savings, Scope.BUSINESS);

        long caught = categories.rememberRule(input, txId("SRC"));

        assertThat(caught).isEqualTo(1);
        assertThat(ruleColumns("G1")).isEqualTo("0|-|-");
        assertThat(shown("PLAIN")).isEqualTo("Groceries|RULE");
    }

    @Test
    void categoriseAfterChangeLooksAtTheRowsAndLogsOnlyACount() {
        deliver(everyday, bookedFrom("NL80SHOP0000000102", -98765, "SecretShop", "secretwords", "G1"));
        categories.addRule(byCounterparty("secretshop", groceries));
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        logger.addAppender(log);
        try {
            categories.categoriseAfterChange();
            categories.categoriseAfterChange();
        } finally {
            logger.detachAppender(log);
        }

        assertThat(shown("G1")).isEqualTo("Groceries|RULE");
        assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly("Looked at the category rules for 1 transactions");
    }

    // ----- a category for a shop without history (docs/decisions/suggest-new-shops.md)

    /** A card payment as a bank sends it: no account number of the shop, and maybe a shop type in the record. */
    private static DeliveredTransaction card(LocalDate date, long cents, String shop, String reference, String shopType) {
        return new DeliveredTransaction(date, null, cents, "EUR", shop, null, "card", TransactionStatus.BOOKED, reference,
                shopType == null ? "{}" : "{\"merchant_category_code\":\"" + shopType + "\"}");
    }

    private void fromBank(DeliveredTransaction... rows) {
        transactions.deliver(everyday.id(), Source.BANK, List.of(rows));
    }

    @Test
    void theShopTypeOfTheBankComesBeforeTheNameAndAnEmptyOneFallsBackToTheName() {
        fromBank(card(DAY, -1000, "Example Gym", "TYPED", "5812"), card(DAY, -1000, "Sample Gym", "EMPTY", ""), card(DAY, -1000, "Other Gym", "UNKNOWN", "0000"),
                card(DAY, -1000, "Alex Sample", "NOTHING", null));

        assertThat(suggestion("TYPED").categoryId()).as("a restaurant, whatever its name").isEqualTo(eatingOut);
        assertThat(suggestion("TYPED").guess()).isEqualTo(new ShopKinds.Guess("restaurant", ShopKinds.Basis.BANK));
        assertThat(suggestion("EMPTY").guess()).isEqualTo(new ShopKinds.Guess("sport", ShopKinds.Basis.NAME));
        assertThat(suggestion("UNKNOWN").guess()).isEqualTo(new ShopKinds.Guess("sport", ShopKinds.Basis.NAME));
        assertThat(suggestion("NOTHING")).isNull();
    }

    @Test
    void theOwnersOwnEarlierPaymentToTheShopComesBeforeWhatItLooksLike() {
        fromBank(card(DAY.minusDays(9), -1000, "Corner Grocery", "BEFORE", "5411"), card(DAY, -1000, "Corner Grocery", "INBOX", "5411"));
        categories.setHand(txId("BEFORE"), eatingOut);

        assertThat(suggestion("INBOX").categoryId()).isEqualTo(eatingOut);
        assertThat(suggestion("INBOX").guess()).isNull();
    }

    @Test
    void aNewShopGetsTheCategoryTheOwnerGivesThatKindOfShop() {
        long lunches = categories.add("Lunches", null).id();
        fromBank(card(DAY.minusDays(9), -1000, "Restaurant One", "R1", null), card(DAY.minusDays(8), -1000, "Restaurant Two", "R2", null),
                card(DAY, -1000, "Restaurant Three", "INBOX", null));
        categories.setHand(txId("R1"), lunches);

        assertThat(suggestion("INBOX").categoryId()).as("one payment is no habit: the category named like the kind").isEqualTo(eatingOut);
        categories.setHand(txId("R2"), lunches);
        assertThat(suggestion("INBOX").categoryId()).as("two are").isEqualTo(lunches);
        categories.archive(lunches);
        assertThat(suggestion("INBOX").categoryId()).as("an archived category is never offered").isEqualTo(eatingOut);
    }

    @Test
    void theHabitCountsTheShopTypesOfEarlierPaymentsAlsoForARowThatHasNone() {
        long lunches = categories.add("Lunches", null).id();
        fromBank(card(DAY.minusDays(9), -1000, "Alex Sample", "T1", "5812"), card(DAY.minusDays(8), -1000, "Robin Example", "T2", "5812"),
                card(DAY, -1000, "Restaurant Example", "INBOX", null));
        categories.setHand(txId("T1"), lunches);
        categories.setHand(txId("T2"), lunches);

        assertThat(suggestion("INBOX").categoryId()).isEqualTo(lunches);
    }

    @Test
    void moneyInATransferAndAKindWithoutAFittingCategoryGetNoGuess() {
        fromBank(card(DAY, 1000, "Corner Grocery", "REFUND", "5411"), card(DAY, -1000, "Corner Grocery", "XFER", "5411"),
                card(DAY, -1000, "Hotel Example", "HOTEL", "7011"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("XFER")).update();

        assertThat(categories.suggestions(List.of(txId("REFUND"), txId("XFER"), txId("HOTEL")))).isEmpty();
        long trips = categories.add("Travel", null).id();
        assertThat(suggestion("HOTEL").categoryId()).as("once the owner has a category for it").isEqualTo(trips);
    }

    @Test
    void aPaymentWithoutACounterpartyIsReadFromItsDescription() {
        fromBank(new DeliveredTransaction(DAY, null, -1000, "EUR", null, null, "RESTAURANT EXAMPLE", TransactionStatus.BOOKED, "NAMELESS", "{}"));

        assertThat(suggestion("NAMELESS").categoryId()).isEqualTo(eatingOut);
    }

    @Test
    void aGuessIsOnlySuggestedAndNeverStoredByItself() {
        fromBank(card(DAY.minusDays(2), -1000, "Corner Grocery", "G1", "5411"), card(DAY.minusDays(1), -1000, "Corner Grocery", "G2", "5411"),
                card(DAY, -1000, "Corner Grocery", "G3", "5411"));
        categories.categoriseNew();

        assertThat(suggestion("G3").categoryId()).isEqualTo(groceries);
        assertThat(List.of(shown("G1"), shown("G2"), shown("G3"))).as("nothing is filed until the owner chooses").containsOnly("-|NONE");
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).isZero();
    }

    // ----- suggestions for the review inbox (issue #310)

    private static DeliveredTransaction on(LocalDate date, long cents, String counterparty, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, "NL10SHOP0000000101", "payment", TransactionStatus.BOOKED, reference, "raw");
    }

    private Suggestions.Suggestion suggestion(String reference) {
        return categories.suggestions(List.of(txId(reference))).get(txId(reference));
    }

    @Test
    void theNewestCategorisedRowOfTheCounterpartyGivesTheSuggestionWhetherHandRuleOrSplitAndTheNextDifferingOneIsAlso() {
        deliver(everyday, on(DAY.minusDays(40), -1000, "Corner Grocery", "H1"), on(DAY.minusDays(30), -1100, "Corner Grocery", "H2"),
                on(DAY.minusDays(20), -1200, "Corner Grocery", "H3"), on(DAY, -1300, "Corner Grocery", "INBOX"));
        categories.setHand(txId("H1"), groceries);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(eatingOut, txId("H2")).update();
        categories.setSplit(txId("H3"), List.of(part(energy, "9.00"), part(shopping(), "")));

        Suggestions.Suggestion picked = suggestion("INBOX");

        assertThat(picked.categoryId()).as("the split's largest part, on the newest row").isEqualTo(energy);
        assertThat(picked.alsoId()).as("the rule's category on the row before it").isEqualTo(eatingOut);
        jdbc.sql("delete from transaction_split_part").update();
        jdbc.sql("delete from transaction_split").update();
        assertThat(suggestion("INBOX").categoryId()).as("without the split the rule's row is the newest").isEqualTo(eatingOut);
        assertThat(suggestion("INBOX").alsoId()).isEqualTo(groceries);
    }

    @Test
    void aSplitGivesItsLargestPartAndATieGoesToTheLowestPosition() {
        deliver(everyday, on(DAY.minusDays(5), -1000, "Corner Grocery", "S1"), on(DAY.minusDays(9), -1000, "Corner Grocery", "S2"),
                on(DAY, -1000, "Corner Grocery", "INBOX"));
        categories.setSplit(txId("S1"), List.of(part(groceries, "5.00"), part(eatingOut, "5.00")));
        categories.setSplit(txId("S2"), List.of(part(shopping(), "2.00"), part(energy, "")));

        assertThat(suggestion("INBOX").categoryId()).as("equal parts: the first one").isEqualTo(groceries);
        assertThat(suggestion("INBOX").alsoId()).as("the next row's largest part").isEqualTo(energy);
    }

    @Test
    void aRowWithAnArchivedCategoryIsPassedOverAndOnlyArchivedHistoryGivesNothing() {
        deliver(everyday, on(DAY.minusDays(20), -1000, "Corner Grocery", "OLD"), on(DAY.minusDays(10), -1000, "Corner Grocery", "NEW"),
                on(DAY, -1000, "Corner Grocery", "INBOX"));
        long retired = categories.add("Retired", null).id();
        categories.setHand(txId("OLD"), groceries);
        categories.setHand(txId("NEW"), retired);
        jdbc.sql("update category set archived = 1 where id = ?").param(retired).update();

        assertThat(suggestion("INBOX").categoryId()).isEqualTo(groceries);
        assertThat(suggestion("INBOX").alsoId()).isNull();
        jdbc.sql("update category set archived = 1 where id = ?").param(groceries).update();
        assertThat(suggestion("INBOX")).isNull();
    }

    @Test
    void historyOfAnotherCounterpartyAnotherScopeATransferOrAnUnreportedRowIsIgnoredAndTheCounterpartyIsComparedFolded() {
        deliver(everyday, on(DAY.minusDays(1), -1000, "Example Energy", "OTHER"), on(DAY.minusDays(2), -1000, "Corner Grocery", "TRANSFER"),
                on(DAY.minusDays(3), -1000, "Corner Grocery", "GONE"), on(DAY.minusDays(4), -1000, "  CORNER   grocery ", "FOLDED"),
                on(DAY, -1000, "Corner Grocery", "INBOX"));
        deliver(company, on(DAY.minusDays(1), -1000, "Corner Grocery", "BUSINESS"));
        categories.setHand(txId("OTHER"), energy);
        categories.setHand(txId("BUSINESS"), businessCosts);
        categories.setHand(txId("TRANSFER"), eatingOut);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("TRANSFER")).update();
        categories.setHand(txId("GONE"), shopping());
        jdbc.sql("update transactions set no_longer_reported_at = '2026-10-01T00:00:00Z' where id = ?").param(txId("GONE")).update();
        categories.setHand(txId("FOLDED"), groceries);

        Suggestions.Suggestion picked = suggestion("INBOX");

        assertThat(picked.categoryId()).isEqualTo(groceries);
        assertThat(picked.alsoId()).isNull();
    }

    @Test
    void aRowMarkedNoCategoryAndAnUncategorisedRowAreNotCategorisedAndNoHistoryGivesNoSuggestion() {
        deliver(everyday, on(DAY.minusDays(1), -1000, "Example Landlord", "NONE"), on(DAY.minusDays(2), -1000, "Example Landlord", "BLANK"),
                on(DAY, -1000, "Example Landlord", "INBOX"));
        categories.setNone(txId("NONE"));

        assertThat(suggestion("INBOX")).isNull();
        categories.setHand(txId("BLANK"), groceries);
        assertThat(suggestion("INBOX").categoryId()).isEqualTo(groceries);
    }

    @Test
    void aRowWithoutACounterpartyAndATransferGetNoSuggestionAndTheHistoryMayBeOlderThanTheInboxStart() {
        jdbc.sql("update review_inbox_start set start_date = '2026-10-01' where id = 1").update();
        deliver(everyday, on(LocalDate.of(2026, 8, 1), -1000, "Corner Grocery", "OLD"), on(DAY, -1000, "Corner Grocery", "INBOX"),
                on(DAY, -1000, "", "NOBODY"), on(DAY, -1000, "Corner Grocery", "XFER"));
        categories.setHand(txId("OLD"), groceries);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("XFER")).update();

        assertThat(suggestion("INBOX").categoryId()).as("a row before the start date counts").isEqualTo(groceries);
        assertThat(suggestion("NOBODY")).isNull();
        assertThat(suggestion("XFER")).isNull();
        assertThat(categories.suggestions(List.of())).isEmpty();
    }

    @Test
    void oneReadGivesEachRowOfAPageItsOwnSuggestionAndWritesNothing() {
        deliver(everyday, on(DAY.minusDays(9), -1000, "Corner Grocery", "H1"), on(DAY.minusDays(8), -1000, "Example Energy", "H2"),
                on(DAY, -1000, "Corner Grocery", "A"), on(DAY, -1000, "Example Energy", "B"), on(DAY, -1000, "Example Landlord", "C"));
        categories.setHand(txId("H1"), groceries);
        categories.setHand(txId("H2"), energy);
        long before = jdbc.sql("select (select count(*) from transactions) + (select count(*) from transaction_category) + (select count(*) from category_rule) "
                + "+ (select count(*) from transaction_review_skip) + (select count(*) from transaction_no_category)").query(Long.class).single();
        String snapshot = jdbc.sql("select group_concat(id || ':' || ifnull(rule_category_id, '') || ':' || rules_checked) from transactions").query(String.class).single();

        var found = categories.suggestions(List.of(txId("A"), txId("B"), txId("C")));

        assertThat(found).hasSize(2);
        assertThat(found.get(txId("A")).categoryId()).isEqualTo(groceries);
        assertThat(found.get(txId("B")).categoryId()).isEqualTo(energy);
        long after = jdbc.sql("select (select count(*) from transactions) + (select count(*) from transaction_category) + (select count(*) from category_rule) "
                + "+ (select count(*) from transaction_review_skip) + (select count(*) from transaction_no_category)").query(Long.class).single();
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.sql("select group_concat(id || ':' || ifnull(rule_category_id, '') || ':' || rules_checked) from transactions").query(String.class).single())
                .isEqualTo(snapshot);
        assertThat(shown("A")).isEqualTo("-|NONE");
    }

    @Test
    void historyIsReadInBatchesSoAnOldRowBeyondTheFirstBatchStillCounts() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            rows.add(on(DAY.minusDays(i), -1000, "Example Energy", "E" + i));
        }
        rows.add(on(DAY.minusDays(60), -1000, "Corner Grocery", "OLD"));
        rows.add(on(DAY, -1000, "Corner Grocery", "INBOX"));
        deliver(everyday, rows.toArray(new DeliveredTransaction[0]));
        for (int i = 1; i <= 7; i++) {
            categories.setHand(txId("E" + i), energy);
        }
        categories.setHand(txId("OLD"), groceries);
        CategoryService small = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), new TransferService(jdbc, CLOCK, manager), 3);

        assertThat(small.suggestions(List.of(txId("INBOX"))).get(txId("INBOX")).categoryId()).isEqualTo(groceries);
    }

    private CategoryService smallBatches() {
        return new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), new TransferService(jdbc, CLOCK, manager), 3);
    }

    @Test
    void theHistoryWindowEndsTwoYearsBeforeTheOldestPageRowAndTheFloorDayStillCounts() {
        LocalDate floor = DAY.minusYears(2);
        deliver(everyday, on(floor.minusDays(1), -1000, "Example Landlord", "BEFORE"), on(floor, -1000, "Example Energy", "ONFLOOR"),
                on(DAY, -1000, "Example Landlord", "G"), on(DAY, -1000, "Example Energy", "E"));
        categories.setHand(txId("BEFORE"), groceries);
        categories.setHand(txId("ONFLOOR"), energy);

        var found = categories.suggestions(List.of(txId("G"), txId("E")));

        assertThat(found).as("one day before the floor is outside").doesNotContainKey(txId("G"));
        assertThat(found.get(txId("E")).categoryId()).as("the floor day is inside").isEqualTo(energy);
    }

    @Test
    void theFloorFollowsTheOldestPageRow() {
        LocalDate oldest = DAY.minusDays(400);
        deliver(everyday, on(oldest.minusYears(2), -1000, "Corner Grocery", "OLD"), on(DAY, -1000, "Corner Grocery", "NEW"),
                on(oldest, -1000, "Corner Grocery", "MID"));
        categories.setHand(txId("OLD"), groceries);

        var found = categories.suggestions(List.of(txId("NEW"), txId("MID")));

        assertThat(found.get(txId("NEW")).categoryId()).isEqualTo(groceries);
        assertThat(found.get(txId("MID")).categoryId()).isEqualTo(groceries);
    }

    @Test
    void batchesOfOnlyUncategorisedRowsDoNotEndTheScan() {
        List<DeliveredTransaction> rows = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            rows.add(on(DAY.minusDays(i), -1000, "Example Telecom", "T" + i));
        }
        rows.add(on(DAY.minusDays(30), -1000, "Corner Grocery", "OLD"));
        rows.add(on(DAY, -1000, "Corner Grocery", "INBOX"));
        deliver(everyday, rows.toArray(new DeliveredTransaction[0]));
        categories.setHand(txId("OLD"), groceries);

        assertThat(smallBatches().suggestions(List.of(txId("INBOX"))).get(txId("INBOX")).categoryId()).isEqualTo(groceries);
    }

    @Test
    void anArchivedCategoryInsideTheWindowIsPassedOverButTheScanNeverGoesPastTheFloor() {
        LocalDate floor = DAY.minusYears(2);
        deliver(everyday, on(floor.minusDays(1), -1000, "Corner Grocery", "BEYOND"), on(DAY.minusDays(10), -1000, "Corner Grocery", "ARCH"),
                on(DAY, -1000, "Corner Grocery", "INBOX"));
        categories.setHand(txId("BEYOND"), eatingOut);
        categories.setHand(txId("ARCH"), energy);
        categories.archive(energy);

        Suggestions.Suggestion picked = smallBatches().suggestions(List.of(txId("INBOX"))).get(txId("INBOX"));

        assertThat(picked == null || picked.categoryId() != eatingOut).as("a row beyond the floor is never read").isTrue();
        categories.unarchive(energy);
        assertThat(suggestion("INBOX").categoryId()).isEqualTo(energy);
    }

    @Test
    void theScanStatementWorksOutTheCategoryOnce() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/finances/categories/CategoryService.java"));
        int from = source.indexOf("public Map<Long, Suggestions.Suggestion> suggestions(");
        int to = source.indexOf("acceptSuggestions", from);
        assertThat(source.substring(from, to).split("SUGGESTION_CATEGORY", -1).length - 1).isEqualTo(1);
    }

    // ----- accepting the suggestions of a page (issue #310)

    private java.util.Map<Long, Long> picks(Object... idAndCategory) {
        java.util.Map<Long, Long> picks = new java.util.LinkedHashMap<>();
        for (int i = 0; i < idAndCategory.length; i += 2) {
            picks.put(txId((String) idAndCategory[i]), (Long) idAndCategory[i + 1]);
        }
        return picks;
    }

    @Test
    void acceptingSuggestionsSetsAHandChoiceOnEachRowWithoutARule() {
        deliver(everyday, on(DAY, -1000, "Corner Grocery", "A"), on(DAY, -1000, "Example Energy", "B"), on(DAY, -1000, "Example Gym", "C"));
        long rules = categories.rules().size();

        int set = categories.acceptSuggestions(picks("A", groceries, "B", energy));

        assertThat(set).isEqualTo(2);
        assertThat(shown("A")).isEqualTo("Groceries|HAND");
        assertThat(shown("B")).isEqualTo("Energy|HAND");
        assertThat(shown("C")).isEqualTo("-|NONE");
        assertThat(categories.rules()).hasSize((int) rules);
    }

    @Test
    void aRowThatLeftTheInboxBetweenShowingAndAcceptingKeepsItsOwnChoiceAndIsNotCounted() {
        deliver(everyday, on(DAY, -1000, "Corner Grocery", "A"), on(DAY, -1000, "Corner Grocery", "B"));
        categories.setHand(txId("B"), eatingOut);

        int set = categories.acceptSuggestions(picks("A", groceries, "B", groceries));

        assertThat(set).isEqualTo(1);
        assertThat(shown("A")).isEqualTo("Groceries|HAND");
        assertThat(shown("B")).isEqualTo("Eating out|HAND");
    }

    @Test
    void acceptingIsRefusedWithNothingStoredForAnArchivedOrWrongScopeCategoryATransferAnUnknownRowAndTheWrongNumberOfPicks() {
        deliver(everyday, on(DAY, -1000, "Corner Grocery", "A"), on(DAY, -1000, "Corner Grocery", "B"), on(DAY, -1000, "Corner Grocery", "XFER"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("XFER")).update();
        long retired = categories.add("Retired", null).id();
        jdbc.sql("update category set archived = 1 where id = ?").param(retired).update();

        assertAcceptRefused(picks("A", groceries, "B", retired), Reason.ARCHIVED);
        assertAcceptRefused(picks("A", groceries, "B", businessCosts), Reason.SCOPE_CONFLICT);
        assertAcceptRefused(picks("A", groceries, "XFER", groceries), Reason.TRANSFER);
        assertAcceptRefused(picks("A", groceries, "B", 99999L), Reason.UNKNOWN_CATEGORY);
        assertAcceptRefused(java.util.Map.of(txId("A"), groceries, 99999L, groceries), Reason.NOT_FOUND);
        assertAcceptRefused(java.util.Map.of(), Reason.NOTHING_CHOSEN);
        java.util.Map<Long, Long> tooMany = new java.util.LinkedHashMap<>();
        for (long i = 1; i <= 51; i++) {
            tooMany.put(i, groceries);
        }
        assertAcceptRefused(tooMany, Reason.TOO_MANY_CHOSEN);
        assertThat(handChoices()).isZero();
    }

    private void assertAcceptRefused(java.util.Map<Long, Long> picks, Reason reason) {
        assertThatThrownBy(() -> categories.acceptSuggestions(picks)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void acceptingLogsOnlyACount() {
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            deliver(everyday, on(DAY, -1234, "Corner Grocery", "A"));
            categories.acceptSuggestions(picks("A", groceries));
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).contains("Accepted a suggested category on 1 transactions")
                .noneMatch(m -> m.contains("Corner") || m.contains("12.34") || m.contains("NL10"));
    }

    // ----- rows that would not fit a new scope of their account (issue #358)

    @Test
    void outOfScopeChoicesCountsHandChoicesOfTheOldScopeButNotBothScopeCategoriesRuleResultsMarksOrOtherAccounts() {
        deliver(everyday, on(DAY, -1234, "Corner Grocery", "H1"), on(DAY, -2000, "Example Gym", "H2"), on(DAY, -3000, "Example Energy", "H3"),
                on(DAY, -4000, "Example Telecom", "H4"), on(DAY, -5000, "Example Landlord", "H5"));
        deliver(company, on(DAY, -6000, "Example Insurance", "H6"));
        categories.setHand(txId("H1"), groceries);
        categories.setHand(txId("H2"), eatingOut); // both scopes
        categories.addRule(byCounterparty("example energy", energy));
        categories.categoriseNew(); // H3 gets a rule result of the old scope
        categories.setNone(txId("H4"));
        categories.setHand(txId("H6"), businessCosts);

        CategoryService.OutOfScopeChoices found = categories.outOfScopeChoices(everyday.id(), Scope.BUSINESS, 20);

        assertThat(found.total()).isEqualTo(1);
        assertThat(found.rows()).singleElement().satisfies(row -> {
            assertThat(row.transactionId()).isEqualTo(txId("H1"));
            assertThat(row.counterparty()).isEqualTo("Corner Grocery");
            assertThat(row.categories()).containsExactly("Groceries");
            assertThat(row.split()).isFalse();
        });
        assertThat(categories.outOfScopeChoices(everyday.id(), Scope.PRIVATE, 20).total()).isZero();
        assertThat(categories.outOfScopeChoices(company.id(), Scope.PRIVATE, 20).rows()).singleElement()
                .satisfies(row -> assertThat(row.categories()).containsExactly("Business costs"));
        assertThat(categories.assignment(txId("H1")).categoryName()).isEqualTo("Groceries"); // nothing was changed
    }

    @Test
    void outOfScopeChoicesCountsASplitOnceAndLetsTheSplitDecideOverAHiddenHandChoice() {
        deliver(everyday, on(DAY, -10000, "Corner Grocery", "P1"), on(DAY, -10000, "Example Gym", "P2"));
        categories.setSplit(txId("P1"), List.of(part(groceries, "60.00"), part(shopping(), "")));
        categories.setHand(txId("P2"), groceries);
        categories.setSplit(txId("P2"), List.of(part(eatingOut, "60.00"), part(income, "")));

        CategoryService.OutOfScopeChoices found = categories.outOfScopeChoices(everyday.id(), Scope.BUSINESS, 20);

        assertThat(found.total()).isEqualTo(1);
        assertThat(found.rows()).singleElement().satisfies(row -> {
            assertThat(row.transactionId()).isEqualTo(txId("P1"));
            assertThat(row.split()).isTrue();
            assertThat(row.categories()).containsExactly("Groceries", "Shopping");
        });
    }

    @Test
    void outOfScopeChoicesReturnsTheTrueTotalAndOnlyTheNewestRowsUpToTheLimit() {
        for (int i = 1; i <= 5; i++) {
            deliver(everyday, on(DAY.plusDays(i), -100 * i, "Corner Grocery", "L" + i));
            categories.setHand(txId("L" + i), groceries);
        }

        CategoryService.OutOfScopeChoices found = categories.outOfScopeChoices(everyday.id(), Scope.BUSINESS, 3);

        assertThat(found.total()).isEqualTo(5);
        assertThat(found.rows()).extracting(CategoryService.OutOfScopeRow::transactionId).containsExactly(txId("L5"), txId("L4"), txId("L3"));
    }

    @Test
    void outOfScopeChoicesIgnoresATransferRowWithAHiddenHandChoice() {
        deliver(everyday, on(DAY, -1234, "Corner Grocery", "T1"), on(DAY, -2000, "Example Gym", "T2"));
        categories.setHand(txId("T1"), groceries);
        categories.setHand(txId("T2"), groceries);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(txId("T1")).update(); // the choice stays, but is hidden

        CategoryService.OutOfScopeChoices found = categories.outOfScopeChoices(everyday.id(), Scope.BUSINESS, 20);

        assertThat(found.total()).isEqualTo(1);
        assertThat(found.rows()).extracting(CategoryService.OutOfScopeRow::transactionId).containsExactly(txId("T2"));
    }

    // ----- the scope change is refused inside the save (issue #531)

    @Test
    void saveUnlessScopeBlockedRefusesAndSavesNothingWhileAnOldScopeChoiceIsLeftAndSavesAfterItIsRemoved() {
        deliver(everyday, on(DAY, -1234, "Corner Grocery", "B1"));
        categories.setHand(txId("B1"), groceries);

        assertThatThrownBy(() -> categories.saveUnlessScopeBlocked(everyday.id(), Scope.BUSINESS, 20,
                () -> accounts.update(everyday.id(), "Everyday", Scope.BUSINESS, Kind.CURRENT, "NL51XMPL0000000001")))
                .isInstanceOfSatisfying(CategoryService.ScopeChangeRefused.class, e -> {
                    assertThat(e.choices().total()).isEqualTo(1);
                    assertThat(e.getMessage()).doesNotContain("Corner").doesNotContain("12.34");
                });
        assertThat(accounts.get(everyday.id()).scope()).isEqualTo(Scope.PRIVATE);

        categories.removeHand(txId("B1"));
        Account changed = categories.saveUnlessScopeBlocked(everyday.id(), Scope.BUSINESS, 20,
                () -> accounts.update(everyday.id(), "Everyday", Scope.BUSINESS, Kind.CURRENT, "NL51XMPL0000000001"));

        assertThat(changed.scope()).isEqualTo(Scope.BUSINESS);
        assertThat(accounts.get(everyday.id()).scope()).isEqualTo(Scope.BUSINESS);
    }

    @Test
    void saveUnlessScopeBlockedRefusesWhenTheRecognitionOfTheNewScopeUnflagsARowWithAHandChoiceAndRollsBackBoth() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "M1", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "M2", "raw"));
        categories.setHand(txId("M1"), groceries); // the hand choice is made while the row is not yet a transfer
        TransferService recognition = new TransferService(jdbc, CLOCK, manager);
        recognition.recognise();
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("M1")).query(Integer.class).single()).isEqualTo(1);

        assertThatThrownBy(() -> categories.saveUnlessScopeBlocked(everyday.id(), Scope.BUSINESS, 20,
                () -> accounts.update(everyday.id(), "Everyday", Scope.BUSINESS, Kind.CURRENT, "NL51XMPL0000000001")))
                .isInstanceOfSatisfying(CategoryService.ScopeChangeRefused.class, e -> assertThat(e.choices().total()).isEqualTo(1));

        assertThat(accounts.get(everyday.id()).scope()).isEqualTo(Scope.PRIVATE);
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("M1")).query(Integer.class).single())
                .as("the recognition is rolled back with the account").isEqualTo(1);
    }

    @Test
    void saveUnlessScopeBlockedLetsAScopeChangeThroughWhenTheRowStaysATransfer() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "M3", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "M4", "raw"));
        categories.setHand(txId("M3"), groceries);
        new TransferService(jdbc, CLOCK, manager).recognise();

        // the savings account moves to business: private -> business stays a transfer, so the hidden choice on M3 does not block
        Account changed = categories.saveUnlessScopeBlocked(savings.id(), Scope.BUSINESS, 20,
                () -> accounts.update(savings.id(), "Savings", Scope.BUSINESS, Kind.SAVINGS, "NL24XMPL0000000002"));

        assertThat(changed.scope()).isEqualTo(Scope.BUSINESS);
    }

    @Test
    void saveUnlessScopeBlockedRefusesWhenRecognitionUnflagsARowOfTheOtherAccountOfAPair() {
        // The steps of the review: Savings to business, Everyday to business, Savings back to private must be refused at the last step.
        TransferService recognition = new TransferService(jdbc, CLOCK, manager);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "N1", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "N2", "raw"));
        categories.setHand(txId("N1"), groceries); // private category, made while the row is no transfer
        recognition.recognise();

        categories.saveUnlessScopeBlocked(savings.id(), Scope.BUSINESS, 20,
                () -> accounts.update(savings.id(), "Savings", Scope.BUSINESS, Kind.SAVINGS, "NL24XMPL0000000002"));
        categories.saveUnlessScopeBlocked(everyday.id(), Scope.BUSINESS, 20,
                () -> accounts.update(everyday.id(), "Everyday", Scope.BUSINESS, Kind.CURRENT, "NL51XMPL0000000001"));
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("N1")).query(Integer.class).single()).isEqualTo(1);

        assertThatThrownBy(() -> categories.saveUnlessScopeBlocked(savings.id(), Scope.PRIVATE, 20,
                () -> accounts.update(savings.id(), "Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002")))
                .isInstanceOfSatisfying(CategoryService.ScopeChangeRefused.class, e -> {
                    assertThat(e.choices().total()).isEqualTo(1);
                    assertThat(e.choices().rows()).singleElement().satisfies(row -> {
                        assertThat(row.transactionId()).isEqualTo(txId("N1"));
                        assertThat(row.categories()).containsExactly("Groceries");
                    });
                });

        assertThat(accounts.get(savings.id()).scope()).isEqualTo(Scope.BUSINESS);
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("N1")).query(Integer.class).single())
                .as("recognition is rolled back with the account").isEqualTo(1);
    }

    @Test
    void markNotTransferIsRefusedWhileARowItFreesCarriesAChoiceOfAnotherScopeThanItsAccountAndWorksAfterItIsRemoved() {
        TransferService recognition = new TransferService(jdbc, CLOCK, manager);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "U1", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "U2", "raw"));
        categories.setHand(txId("U1"), groceries);
        recognition.recognise();
        categories.saveUnlessScopeBlocked(savings.id(), Scope.BUSINESS, 20,
                () -> accounts.update(savings.id(), "Savings", Scope.BUSINESS, Kind.SAVINGS, "NL24XMPL0000000002"));
        categories.saveUnlessScopeBlocked(everyday.id(), Scope.BUSINESS, 20,
                () -> accounts.update(everyday.id(), "Everyday", Scope.BUSINESS, Kind.CURRENT, "NL51XMPL0000000001"));
        // business to business stays a transfer, with the private choice hidden under it

        for (String side : List.of("U1", "U2")) { // either side of the pair: the other half carries the choice
            assertThatThrownBy(() -> recognition.markNotTransfer(txId(side))).isInstanceOfSatisfying(finances.accounts.TransferException.class,
                    e -> assertThat(e.reason()).isEqualTo(finances.accounts.TransferException.Reason.SCOPE_CHOICE));
        }
        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1").query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Integer.class).single()).isZero();

        categories.removeHand(txId("U1"));
        recognition.markNotTransfer(txId("U2"));

        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1").query(Integer.class).single()).isZero();
    }

    // ----- an own IBAN entry that is removed or changes scope must not free a row that shows a category of the other scope (issue #603)

    private OwnIbanService ownIbans() {
        return new OwnIbanService(jdbc, CLOCK, manager, new TransferService(jdbc, CLOCK, manager));
    }

    private void handChoiceWithoutChecks(long transactionId, long categoryId) {
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, ?)").params(transactionId, categoryId, "2026-06-01T10:00:00Z").update();
    }

    @Test
    void removingAnOwnIbanIsRefusedWhileARowItFreesCarriesAChoiceOfAnotherScopeThanItsAccountAndWorksAfterItIsRemoved() {
        OwnIbanService ownIbans = ownIbans();
        long entry = ownIbans.add("NL24XMPL0000000002", "Old savings", Scope.PRIVATE).id();
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "O1", "raw"));
        new TransferService(jdbc, CLOCK, manager).recognise();
        handChoiceWithoutChecks(txId("O1"), businessCosts); // the choice sits under the transfer: it shows no category
        assertThat(isTransfer("O1")).isTrue();

        assertThatThrownBy(() -> categories.saveUnlessItFreesChoices(20, () -> {
            ownIbans.remove(entry);
            return null;
        })).isInstanceOfSatisfying(CategoryService.ScopeChangeRefused.class, e -> {
            assertThat(e.choices().total()).isEqualTo(1);
            assertThat(e.choices().rows()).extracting(CategoryService.OutOfScopeRow::transactionId).containsExactly(txId("O1"));
            assertThat(e.choices().rows().get(0).categories()).containsExactly("Business costs");
        });
        assertThat(ownIbans.list()).as("the entry is still there").hasSize(1);
        assertThat(isTransfer("O1")).as("and the row is still a transfer").isTrue();

        categories.removeHand(txId("O1"));
        categories.saveUnlessItFreesChoices(20, () -> {
            ownIbans.remove(entry);
            return null;
        });

        assertThat(ownIbans.list()).isEmpty();
        assertThat(isTransfer("O1")).isFalse();
    }

    @Test
    void changingTheScopeOfAnOwnIbanIsRefusedWhileARowItFreesCarriesAChoiceOfAnotherScopeThanItsAccount() {
        OwnIbanService ownIbans = ownIbans();
        long entry = ownIbans.add("NL24XMPL0000000002", "Old savings", Scope.BUSINESS).id();
        deliver(company, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "O2", "raw"));
        new TransferService(jdbc, CLOCK, manager).recognise();
        handChoiceWithoutChecks(txId("O2"), groceries); // a private category under a business account's transfer
        assertThat(isTransfer("O2")).isTrue();

        assertThatThrownBy(() -> categories.saveUnlessItFreesChoices(20, () -> ownIbans.update(entry, "Old savings", Scope.PRIVATE)))
                .isInstanceOfSatisfying(CategoryService.ScopeChangeRefused.class, e -> assertThat(e.choices().total()).isEqualTo(1));
        assertThat(ownIbans.list().get(0).scope()).as("nothing was saved").isEqualTo(Scope.BUSINESS);
        assertThat(isTransfer("O2")).isTrue();

        // A change of the name only frees nothing, so it is never refused.
        assertThat(categories.saveUnlessItFreesChoices(20, () -> ownIbans.update(entry, "Renamed", Scope.BUSINESS)).name()).isEqualTo("Renamed");
    }

    @Test
    void removingAnOwnIbanThatFreesRowsWithoutAChoiceOfAnotherScopeIsNotRefused() {
        OwnIbanService ownIbans = ownIbans();
        long entry = ownIbans.add("NL24XMPL0000000002", "Old savings", Scope.PRIVATE).id();
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "O3", "raw"));
        new TransferService(jdbc, CLOCK, manager).recognise();
        handChoiceWithoutChecks(txId("O3"), groceries); // of the account's own scope: fits once the row counts again

        categories.saveUnlessItFreesChoices(20, () -> {
            ownIbans.remove(entry);
            return null;
        });

        assertThat(ownIbans.list()).isEmpty();
    }

    private boolean isTransfer(String reference) {
        return jdbc.sql("select is_transfer from transactions where reference = ?").param(reference).query(Integer.class).single() == 1;
    }

    @Test
    void saveUnlessScopeBlockedDoesNotCheckASaveThatKeepsTheScope() {
        deliver(everyday, on(DAY, -1234, "Corner Grocery", "B2"));
        categories.setHand(txId("B2"), groceries);

        Account renamed = categories.saveUnlessScopeBlocked(everyday.id(), Scope.PRIVATE, 20,
                () -> accounts.update(everyday.id(), "Renamed", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"));

        assertThat(renamed.name()).isEqualTo("Renamed");
    }

    @Test
    void aSplitMayKeepACategoryOfTheOldScopeItAlreadyHasButCannotAddAnotherOne() {
        deliver(everyday, on(DAY, -10000, "Corner Grocery", "K1"));
        long id = txId("K1");
        categories.setSplit(id, List.of(part(groceries, "60.00"), part(eatingOut, "")));
        jdbc.sql("update account set scope = 'business' where id = ?").param(everyday.id()).update();

        categories.setSplit(id, List.of(part(groceries, "70.00"), part(eatingOut, "")));

        assertThat(categories.split(id).orElseThrow().parts()).extracting(Split.Part::amountCents).containsExactly(-7000L, -3000L);
        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "70.00"), part(shopping(), ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.SCOPE_CONFLICT));
    }

    // ----- rules that an account's new scope would leave in contradiction (issue #359)

    @Test
    void outOfScopeRulesListsExactlyTheContradictingRulesOfTheAccountInRuleOrderAndWritesNothing() {
        long first = categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, everyday.id(), null, null, groceries)).id();
        categories.addRule(new CategoryService.RuleInput("example client", null, null, company.id(), null, null, income)); // another account
        categories.addRule(byCounterparty("example energy", energy)); // no account limit
        long third = categories.addRule(new CategoryService.RuleInput("example gym", null, null, everyday.id(), Scope.PRIVATE, null, income)).id();
        categories.addRule(new CategoryService.RuleInput("example telecom", null, null, everyday.id(), null, null, income)); // both scopes: fits
        String before = jdbc.sql("select group_concat(id || position || coalesce(account_id, '') || coalesce(scope, '') || category_id) from category_rule")
                .query(String.class).single();

        assertThat(categories.outOfScopeRules(everyday.id(), Scope.BUSINESS))
                .containsExactly(new CategoryService.OutOfScopeRule(first, 1, "Groceries"), new CategoryService.OutOfScopeRule(third, 4, "Income"));
        assertThat(categories.outOfScopeRules(everyday.id(), Scope.PRIVATE)).isEmpty();
        assertThat(jdbc.sql("select group_concat(id || position || coalesce(account_id, '') || coalesce(scope, '') || category_id) from category_rule")
                .query(String.class).single()).isEqualTo(before);
    }

    // ----- removing the account limit of the rules that never match (issue #537)

    @Test
    void clearingTheAccountLimitsChangesOnlyTheFlaggedRulesAndOnlyTheLimit() {
        long flaggedFirst = categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, everyday.id(), null, null, groceries)).id();
        long fits = categories.addRule(new CategoryService.RuleInput("example client", null, null, company.id(), null, null, income)).id();
        long noLimit = categories.addRule(byCounterparty("example energy", energy)).id();
        long flaggedSecond = categories.addRule(new CategoryService.RuleInput("example gym", null, null, everyday.id(), Scope.PRIVATE, null, income)).id();
        jdbc.sql("update account set scope = 'business' where id = ?").param(everyday.id()).update();
        deliver(everyday, on(DAY, -1234, "Corner Grocery", "K1"));
        categories.categoriseNew();
        String before = jdbc.sql("select group_concat(id || '|' || position || '|' || coalesce(counterparty, '') || '|' || coalesce(scope, '') || '|' || category_id"
                + " || '|' || coalesce(category_hint, ''), ';') from category_rule order by id").query(String.class).single();
        long transactionsBefore = jdbc.sql("select count(*) from transactions where rule_id is not null").query(Long.class).single();

        assertThat(categories.neverMatchingRules()).extracting(CategoryRule::id).containsExactly(flaggedFirst, flaggedSecond);
        CategoryService.LimitsCleared done = categories.clearAccountLimits(Set.of(flaggedFirst, flaggedSecond));

        assertThat(done).isEqualTo(new CategoryService.LimitsCleared(true, 2));
        assertThat(categories.rules()).extracting(CategoryRule::id, CategoryRule::accountId)
                .containsExactly(org.assertj.core.api.Assertions.tuple(flaggedFirst, null), org.assertj.core.api.Assertions.tuple(fits, company.id()),
                        org.assertj.core.api.Assertions.tuple(noLimit, null), org.assertj.core.api.Assertions.tuple(flaggedSecond, null));
        assertThat(jdbc.sql("select group_concat(id || '|' || position || '|' || coalesce(counterparty, '') || '|' || coalesce(scope, '') || '|' || category_id"
                + " || '|' || coalesce(category_hint, ''), ';') from category_rule order by id").query(String.class).single()).isEqualTo(before);
        assertThat(jdbc.sql("select count(*) from transactions where rule_id is not null").query(Long.class).single()).isEqualTo(transactionsBefore);
        assertThat(categories.neverMatchingRules()).isEmpty();
    }

    @Test
    void aFlaggedRuleOnAnArchivedCategoryIsNotFreed() {
        long gym = categories.add("Gym", Scope.PRIVATE).id();
        long archivedRule = categories.addRule(new CategoryService.RuleInput("example gym", null, null, everyday.id(), null, null, gym)).id();
        long other = categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, everyday.id(), null, null, groceries)).id();
        jdbc.sql("update account set scope = 'business' where id = ?").param(everyday.id()).update();
        categories.archive(gym);

        assertThat(categories.neverMatchingRules()).extracting(CategoryRule::id).containsExactly(archivedRule, other);
        assertThat(categories.clearableRules()).extracting(CategoryRule::id).containsExactly(other);
        assertThat(categories.clearAccountLimits(Set.of(archivedRule, other))).isEqualTo(new CategoryService.LimitsCleared(false, 0));
        assertThat(categories.clearAccountLimits(Set.of(other))).isEqualTo(new CategoryService.LimitsCleared(true, 1));

        assertThat(categories.rule(archivedRule).accountId()).isEqualTo(everyday.id());
        assertThat(categories.rule(other).accountId()).isNull();
    }

    @Test
    void clearingTheAccountLimitsChangesNothingWhenTheFlaggedRulesAreNotTheOnesShown() {
        long first = categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, everyday.id(), null, null, groceries)).id();
        long second = categories.addRule(new CategoryService.RuleInput("example gym", null, null, company.id(), null, null, income)).id();
        jdbc.sql("update account set scope = 'business' where id = ?").param(everyday.id()).update();

        assertThat(categories.clearAccountLimits(Set.of())).isEqualTo(new CategoryService.LimitsCleared(false, 0));
        assertThat(categories.clearAccountLimits(Set.of(first, second))).isEqualTo(new CategoryService.LimitsCleared(false, 0));
        assertThat(categories.clearAccountLimits(Set.of(first, 99999L))).isEqualTo(new CategoryService.LimitsCleared(false, 0));
        jdbc.sql("update account set scope = 'private' where id = ?").param(everyday.id()).update();
        assertThat(categories.clearAccountLimits(Set.of(first))).isEqualTo(new CategoryService.LimitsCleared(false, 0));

        assertThat(categories.rule(first).accountId()).isEqualTo(everyday.id());
        assertThat(categories.rule(second).accountId()).isEqualTo(company.id());
    }

    // ----- advances: a part of a split advanced for a person (issue #156)

    private static SplitParts.Row advanced(String person, String amount) {
        return new SplitParts.Row("", person, amount, "");
    }

    /** A dinner of -90.00 for three: 30.00 under Eating out and 30.00 advanced for each of two people. */
    private long dinner() {
        deliver(everyday, booked(-9000, "Corner Grocery", "Dinner", "D1"));
        long id = txId("D1");
        categories.setSplit(id, List.of(part(eatingOut, "30.00"), advanced("Robin Example", "30.00"), advanced("Alex Sample", "")));
        return id;
    }

    private long advanceRows() {
        return jdbc.sql("select count(*) from split_advance").query(Long.class).single();
    }

    private void settle(long advanceId, long incomingTransaction, long cents) {
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, ?, '2026-11-01T10:00:00Z')")
                .params(advanceId, incomingTransaction, cents).update();
    }

    @Test
    void aSplitWithOneCategoryPartAndTwoAdvancesStoresOnePartAndTwoAdvancesAndReturnsBothLists() {
        long id = dinner();

        Split split = categories.split(id).orElseThrow();

        assertThat(split.parts()).extracting(Split.Part::categoryName).containsExactly("Eating out");
        assertThat(split.advances()).extracting(Split.AdvancePart::person).containsExactly("Robin Example", "Alex Sample");
        assertThat(split.advances()).extracting(Split.AdvancePart::amountCents).containsExactly(-3000L, -3000L);
        assertThat(split.advances()).extracting(Split.AdvancePart::position).containsExactly(1, 2);
        assertThat(jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single()).isEqualTo(1);
        assertThat(advanceRows()).isEqualTo(2);
        assertThat(categories.splits(List.of(id)).get(id).advances()).hasSize(2);
        assertThat(categories.storedAdvances()).extracting(StoredAdvance::person).containsExactly("Robin Example", "Alex Sample");
        assertThat(categories.storedSettlements()).isEmpty();
    }

    @Test
    void editingAnUnsettledAdvanceKeepsItsIdWhileItsPositionStaysAndDroppingOneRemovesIt() {
        long id = dinner();
        long robin = categories.split(id).orElseThrow().advances().getFirst().id();

        categories.setSplit(id, List.of(part(eatingOut, "50.00"), advanced("Robin Example", "40.00")));

        Split edited = categories.split(id).orElseThrow();
        assertThat(edited.advances()).hasSize(1);
        assertThat(edited.advances().getFirst().id()).isEqualTo(robin);
        assertThat(edited.advances().getFirst().amountCents()).isEqualTo(-4000);
        assertThat(advanceRows()).isEqualTo(1);
    }

    @Test
    void anAdvancedPartIsRefusedOnAnIncomingRowAPendingRowABusinessAccountAndTheBookkeepingAccountAndNothingIsStored() {
        deliver(everyday, booked(9000, "Example Client BV", "Incoming", "I1"));
        deliver(everyday, new DeliveredTransaction(DAY, null, -9000, "EUR", "Corner Grocery", "NL10SHOP0000000101", "Pending", TransactionStatus.PENDING,
                "P1", "raw"));
        deliver(company, booked(-9000, "Corner Grocery", "Business dinner", "B1"));
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(DAY, null, -9000, "EUR", "Corner Grocery", null, "Expense",
                TransactionStatus.BOOKED, "K1", "raw")), DAY.withDayOfMonth(1), Removal.GUARDED);
        long before = splitRows();

        for (String reference : List.of("I1", "P1", "B1")) {
            long id = txId(reference);
            assertThatThrownBy(() -> categories.setSplit(id, List.of(advanced("Robin Example", "30.00"), advanced("Alex Sample", ""))))
                    .as(reference).isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ADVANCE_NOT_ALLOWED));
        }
        long expense = jdbc.sql("select id from transactions where account_id = ?").param(bookkeeping.id()).query(Long.class).single();
        assertThatThrownBy(() -> categories.setSplit(expense, List.of(advanced("Robin Example", "30.00"), advanced("Alex Sample", ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ADVANCE_NOT_ALLOWED));

        assertThat(splitRows()).isEqualTo(before);
        assertThat(advanceRows()).isZero();
    }

    @Test
    void aTransferCannotCarryAnAdvance() {
        deliver(everyday, booked(-9000, "Corner Grocery", "Dinner", "T1"));
        jdbc.sql("update transactions set is_transfer = 1 where reference = 'T1'").update();

        assertThatThrownBy(() -> categories.setSplit(txId("T1"), List.of(advanced("Robin Example", "30.00"), part(eatingOut, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.TRANSFER));
        assertThat(advanceRows()).isZero();
    }

    @Test
    void aSplitWithASettledAdvanceIsLockedUntilTheRepaymentIsUnlinked() {
        long id = dinner();
        deliver(everyday, booked(3000, "Robin Example", "Back", "R1"));
        settle(categories.split(id).orElseThrow().advances().getFirst().id(), txId("R1"), 3000);
        long before = splitRows() + advanceRows();

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(eatingOut, "60.00"), advanced("Alex Sample", ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ADVANCE_SETTLED));
        assertThatThrownBy(() -> categories.removeSplit(id))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.ADVANCE_SETTLED));

        assertThat(splitRows() + advanceRows()).isEqualTo(before);
        assertThat(categories.split(id).orElseThrow().advances()).extracting(Split.AdvancePart::person).containsExactly("Robin Example", "Alex Sample");
        jdbc.sql("delete from advance_settlement").update();
        categories.removeSplit(id);
        assertThat(advanceRows()).isZero();
        assertThat(categories.split(id)).isEmpty();
    }

    @Test
    void aRowThatIsLinkedAsARepaymentCannotBeSplit() {
        long id = dinner();
        deliver(everyday, booked(3000, "Robin Example", "Back", "R1"));
        settle(categories.split(id).orElseThrow().advances().getFirst().id(), txId("R1"), 3000);

        assertThatThrownBy(() -> categories.setSplit(txId("R1"), List.of(part(groceries, "10.00"), part(energy, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.REPAYMENT));
        assertThat(categories.split(txId("R1"))).isEmpty();
    }

    @Test
    void savingASplitLogsACountAndNoNameOrAmount() {
        deliver(everyday, booked(-9000, "Corner Grocery", "Dinner", "L1"));
        try (LogCapture log = LogCapture.open()) {
            categories.setSplit(txId("L1"), List.of(part(eatingOut, "30.00"), advanced("Robin Example", "30.00"), advanced("Alex Sample", "")));
            try {
                categories.setSplit(txId("L1"), List.of(part(eatingOut, "30.00"), advanced("Robin Example", "31.00")));
            } catch (CategoryException expected) {
                assertThat(expected.getMessage()).doesNotContain("Robin");
            }
            assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage).contains("Saved a split of 3 parts")
                    .noneMatch(m -> m.contains("Robin") || m.contains("Alex") || m.contains("30.00") || m.contains("3000"));
        }
    }

    @Test
    void theReviewInboxLeavesOutALinkedRepaymentAndListsItAgainAfterUnlinking() {
        long id = dinner();
        deliver(everyday, booked(3000, "Robin Example", "Back", "R1"));
        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactly("R1");
        settle(categories.split(id).orElseThrow().advances().getFirst().id(), txId("R1"), 3000);

        assertThat(transactions.reviewInbox(0).items()).isEmpty();
        assertThat(transactions.reviewInboxCount()).isZero();

        jdbc.sql("delete from advance_settlement").update();

        assertThat(transactions.reviewInbox(0).items()).extracting(t -> t.reference()).containsExactly("R1");
    }

    // ----- a part of a split without a category (issue #258)

    private static SplitParts.Row noCategory(String amount, String note) {
        return new SplitParts.Row(SplitParts.NO_CATEGORY, "", amount, note);
    }

    @Test
    void aSplitWithCategoryNoCategoryAndAdvancedPartsStoresEachKindApartAndReturnsAllThreeLists() {
        deliver(everyday, booked(-9000, "Corner Grocery", "Dinner", "N1"));
        long id = txId("N1");

        categories.setSplit(id, List.of(part(eatingOut, "30.00"), noCategory("20.00", "cash"), advanced("Robin Example", "30.00"), noCategory("", "")));

        Split split = categories.split(id).orElseThrow();
        assertThat(split.parts()).extracting(Split.Part::categoryName).containsExactly("Eating out");
        assertThat(split.noCategory()).extracting(Split.NoCategoryPart::amountCents).containsExactly(-2000L, -1000L);
        assertThat(split.noCategory()).extracting(Split.NoCategoryPart::position).containsExactly(1, 2);
        assertThat(split.noCategory().getFirst().note()).isEqualTo("cash");
        assertThat(split.noCategory().get(1).hasNote()).isFalse();
        assertThat(split.advances()).hasSize(1);
        assertThat(categories.splits(List.of(id)).get(id).noCategory()).hasSize(2);
        assertThat(categories.storedNoCategoryParts()).extracting(StoredNoCategoryPart::position).containsExactly(1, 2);
        assertThat(categories.storedNoCategoryParts()).extracting(p -> p.amount().cents()).containsExactly(-2000L, -1000L);
        assertThat(jdbc.sql("select count(*) from transaction_split_part").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aSplitOfOnlyNoCategoryPartsIsStoredAndEditingKeepsAPartsIdWhileItsPositionStaysAndDroppingOneRemovesIt() {
        deliver(everyday, booked(-6000, "Corner Grocery", "Shopping", "N2"));
        long id = txId("N2");
        categories.setSplit(id, List.of(noCategory("20.00", ""), noCategory("", "")));
        long first = categories.split(id).orElseThrow().noCategory().getFirst().id();

        categories.setSplit(id, List.of(noCategory("40.00", ""), part(eatingOut, "")));

        Split edited = categories.split(id).orElseThrow();
        assertThat(edited.noCategory()).hasSize(1);
        assertThat(edited.noCategory().getFirst().id()).isEqualTo(first);
        assertThat(edited.noCategory().getFirst().amountCents()).isEqualTo(-4000);
        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void removingASplitClearsItsNoCategoryPartsAndTheHandChoiceUnderItComesBack() {
        deliver(everyday, booked(-6000, "Corner Grocery", "Shopping", "N3"));
        long id = txId("N3");
        categories.setHand(id, eatingOut);
        categories.setSplit(id, List.of(noCategory("20.00", ""), part(eatingOut, "")));

        categories.removeSplit(id);

        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isZero();
        assertThat(categories.split(id)).isEmpty();
        assertThat(jdbc.sql("select category_id from transaction_category where transaction_id = ?").param(id).query(Long.class).single()).isEqualTo(eatingOut);
    }

    @Test
    void aNoCategoryPartIsRefusedOnATransferAndTogetherWithAPersonAndNothingIsStored() {
        deliver(everyday, booked(-6000, "Corner Grocery", "Shopping", "N4"));
        long id = txId("N4");

        assertThatThrownBy(() -> categories.setSplit(id, List.of(new SplitParts.Row(SplitParts.NO_CATEGORY, "Robin Example", "20.00", ""), part(eatingOut, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.SPLIT_PART_BOTH));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(id).update();
        assertThatThrownBy(() -> categories.setSplit(id, List.of(noCategory("20.00", ""), part(eatingOut, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.TRANSFER));
        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isZero();
        assertThat(categories.split(id)).isEmpty();
    }

    @Test
    void aNoCategoryPartAnyScopeAndEitherSignIsAllowed() {
        Account company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "");
        deliver(company, booked(5000, "Example Client BV", "Incoming", "N5"));
        long id = txId("N5");

        categories.setSplit(id, List.of(noCategory("20.00", ""), noCategory("", "")));

        assertThat(categories.split(id).orElseThrow().noCategory()).extracting(Split.NoCategoryPart::amountCents).containsExactly(2000L, 3000L);
    }

    // ----- a way out of a refused scope change (issue #503)

    private void toBusiness(Account account) {
        categories.saveUnlessScopeBlocked(account.id(), Scope.BUSINESS, 20,
                () -> accounts.update(account.id(), account.name(), Scope.BUSINESS, account.kind(), account.iban()));
    }

    @Test
    void clearingTheBlockingChoicesRemovesExactlyThoseAndTheScopeChangeThenSavesAndNothingElseChanges() {
        for (String reference : List.of("C1", "C2", "C3", "KEEP")) {
            deliver(everyday, booked(-1234, "Corner Grocery", "Shop " + reference, reference));
        }
        for (String reference : List.of("C1", "C2", "C3")) {
            categories.setHand(txId(reference), groceries);
        }
        categories.setHand(txId("KEEP"), id("Income")); // a category of a scope that fits the new one is not a blocker
        long rule = categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, groceries)).id();
        String others = "select group_concat(transaction_id || ':' || category_id) from transaction_category where transaction_id = " + txId("KEEP");
        String othersBefore = jdbc.sql(others).query(String.class).single();
        long rulesBefore = jdbc.sql("select count(*) from category_rule where id = ?").param(rule).query(Long.class).single();

        CategoryService.ScopeChangeBlock block = categories.scopeChangeBlock(everyday.id(), Scope.BUSINESS, 20);

        assertThat(block.choices().total()).isEqualTo(3);
        assertThat(block.plan().choices()).isEqualTo(3);
        assertThat(block.plan().splits()).isZero();
        assertThat(accounts.get(everyday.id()).scope()).as("the dry run writes nothing").isEqualTo(Scope.PRIVATE);
        assertThatThrownBy(() -> toBusiness(everyday)).isInstanceOf(CategoryService.ScopeChangeRefused.class);

        CategoryService.ClearPlan done = categories.clearScopeBlockers(everyday.id(), Scope.BUSINESS);

        assertThat(done.choices()).isEqualTo(3);
        assertThat(jdbc.sql("select count(*) from transaction_category where category_id = ?").param(groceries).query(Long.class).single()).isZero();
        assertThat(jdbc.sql(others).query(String.class).single()).isEqualTo(othersBefore);
        assertThat(jdbc.sql("select count(*) from category_rule where id = ?").param(rule).query(Long.class).single()).isEqualTo(rulesBefore);
        assertThat(accounts.get(everyday.id()).scope()).as("the owner saves the scope change afterwards").isEqualTo(Scope.PRIVATE);
        toBusiness(everyday);
        assertThat(accounts.get(everyday.id()).scope()).isEqualTo(Scope.BUSINESS);
        assertThat(categories.clearScopeBlockers(everyday.id(), Scope.BUSINESS).isEmpty()).as("nothing is left to clear").isTrue();
    }

    @Test
    void clearingRemovesAWholeSplitThatHoldsACategoryOfTheOtherScopeAndTheHandChoiceUnderItButNotAnotherSplit() {
        deliver(everyday, booked(-3000, "Corner Grocery", "Shop", "S1"), booked(-3000, "Corner Grocery", "Shop", "S2"));
        categories.setHand(txId("S1"), groceries); // under the split; counts once the split is gone
        categories.setSplit(txId("S1"), List.of(part(groceries, "10.00"), noCategory("10.00", ""), advancedPart("Robin Example", "")));
        categories.setSplit(txId("S2"), List.of(part(id("Income"), "10.00"), part(id("Income"), "")));

        CategoryService.ScopeChangeBlock block = categories.scopeChangeBlock(everyday.id(), Scope.BUSINESS, 20);
        assertThat(block.choices().rows()).extracting(CategoryService.OutOfScopeRow::transactionId).containsExactly(txId("S1"));
        assertThat(block.plan().splits()).isEqualTo(1);
        assertThat(block.plan().choices()).isEqualTo(1);
        assertThat(block.plan().parts()).isEqualTo(3);

        categories.clearScopeBlockers(everyday.id(), Scope.BUSINESS);

        assertThat(categories.split(txId("S1"))).isEmpty();
        assertThat(jdbc.sql("select count(*) from split_no_category_part").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from split_advance").query(Long.class).single()).isZero();
        assertThat(hand("S1")).isEqualTo("-");
        assertThat(categories.split(txId("S2"))).isPresent();
        toBusiness(everyday);
    }

    private String hand(String reference) {
        return jdbc.sql("select cast(category_id as text) from transaction_category where transaction_id = ?").param(txId(reference)).query(String.class)
                .optional().orElse("-");
    }

    private static SplitParts.Row advancedPart(String person, String amount) {
        return new SplitParts.Row("", person, amount, "");
    }

    @Test
    void aSplitWithARepaymentLinkedToItsAdvanceStaysAndIsCountedAsKept() {
        deliver(everyday, booked(-3000, "Corner Grocery", "Shop", "K1"), booked(1000, "Robin Example", "Back", "K2"));
        categories.setSplit(txId("K1"), List.of(part(groceries, "10.00"), advancedPart("Robin Example", "")));
        long advance = jdbc.sql("select id from split_advance").query(Long.class).single();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, 1000, '2026-11-01T10:00:00Z')")
                .params(advance, txId("K2")).update();

        CategoryService.ClearPlan done = categories.clearScopeBlockers(everyday.id(), Scope.BUSINESS);

        assertThat(done.splits()).isZero();
        assertThat(done.keptIds()).containsExactly(txId("K1"));
        assertThat(categories.split(txId("K1"))).isPresent();
    }

    @Test
    void theDryRunSeesATransferRowTheNewScopeUnflagsThatTheOldCheckSkipsAndClearingItsChoiceLetsTheChangeThrough() {
        TransferService recognition = new TransferService(jdbc, CLOCK, manager);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "V1", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "V2", "raw"));
        categories.setHand(txId("V1"), groceries);
        recognition.recognise();
        toBusiness(savings);
        toBusiness(everyday);
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("V1")).query(Integer.class).single()).isEqualTo(1);

        assertThat(categories.outOfScopeChoices(savings.id(), Scope.PRIVATE, 20).total()).as("the check that skips transfer rows").isZero();
        CategoryService.ScopeChangeBlock block = categories.scopeChangeBlock(savings.id(), Scope.PRIVATE, 20);
        assertThat(block.choices().rows()).extracting(CategoryService.OutOfScopeRow::transactionId).containsExactly(txId("V1"));
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("V1")).query(Integer.class).single())
                .as("the dry run is rolled back").isEqualTo(1);

        categories.clearScopeBlockers(savings.id(), Scope.PRIVATE);
        categories.saveUnlessScopeBlocked(savings.id(), Scope.PRIVATE, 20,
                () -> accounts.update(savings.id(), "Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002"));

        assertThat(accounts.get(savings.id()).scope()).isEqualTo(Scope.PRIVATE);
    }

    @Test
    void aSplitPartOfAnotherScopeOnTheOtherAccountOfAPairBlocksTheChange() {
        TransferService recognition = new TransferService(jdbc, CLOCK, manager);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "P1", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "P2", "raw"));
        categories.setSplit(txId("P1"), List.of(part(groceries, "40.00"), part(id("Shopping"), ""))); // private categories, made while the row is no transfer
        recognition.recognise();
        toBusiness(savings);
        toBusiness(everyday);
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(txId("P1")).query(Integer.class).single()).isEqualTo(1);

        assertThatThrownBy(() -> categories.saveUnlessScopeBlocked(savings.id(), Scope.PRIVATE, 20,
                () -> accounts.update(savings.id(), "Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002")))
                .isInstanceOfSatisfying(CategoryService.ScopeChangeRefused.class, e -> {
                    assertThat(e.choices().total()).isEqualTo(1);
                    assertThat(e.choices().rows()).singleElement().satisfies(row -> {
                        assertThat(row.transactionId()).isEqualTo(txId("P1"));
                        assertThat(row.split()).isTrue();
                        assertThat(row.categories()).containsExactly("Groceries", "Shopping");
                    });
                });
        assertThat(accounts.get(savings.id()).scope()).isEqualTo(Scope.BUSINESS);
    }

    @Test
    void theRefusalToFreeATransferCarriesTheIdsOfTheBlockingRows() {
        TransferService recognition = new TransferService(jdbc, CLOCK, manager);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        deliver(everyday, new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL24XMPL0000000002", "move", TransactionStatus.BOOKED, "Y1", "raw"));
        deliver(savings, new DeliveredTransaction(DAY, null, 10000, "EUR", "Sam Voorbeeld", "NL51XMPL0000000001", "move", TransactionStatus.BOOKED, "Y2", "raw"));
        categories.setHand(txId("Y1"), groceries);
        recognition.recognise();
        toBusiness(savings);
        toBusiness(everyday);

        assertThatThrownBy(() -> recognition.markNotTransfer(txId("Y2"))).isInstanceOfSatisfying(finances.accounts.TransferException.class,
                e -> assertThat(e.blocking()).containsExactly(txId("Y1")));
    }

    // ----- the row of a refusal of a split, as numbered on the page (issue #708)

    @Test
    void aRefusedCategoryOfASplitNamesItsRowAsPostedAfterAnEmptyRow() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S1"));
        long id = txId("S1");
        long archived = categories.add("Old split category", null).id();
        categories.archive(archived);

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "60.00"), new SplitParts.Row("", "", "", ""), part(archived, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.ARCHIVED);
                    assertThat(e.field()).isEqualTo("category");
                    assertThat(e.row()).isEqualTo(3);
                    assertThat(e.getMessage()).isEqualTo("refused: ARCHIVED (category)");
                });
        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "60.00"), part(99999, ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.UNKNOWN_CATEGORY);
                    assertThat(e.row()).isEqualTo(2);
                });
        assertThat(categories.split(id)).isEmpty();
    }

    @Test
    void anAdvancedPartOnIncomingMoneyIsRefusedAtTheRowOfTheFirstPerson() {
        deliver(everyday, booked(10000, "Example Client BV", "Payment", "S2"));
        long id = txId("S2");

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "40.00"), advanced("Robin Example", ""))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.ADVANCE_NOT_ALLOWED);
                    assertThat(e.field()).isEqualTo("person");
                    assertThat(e.row()).isEqualTo(2);
                });
    }

    @Test
    void aRefusalAboutTheWholeSplitHasNoRow() {
        deliver(everyday, booked(-10000, "Corner Grocery", "Big shop", "S3"));
        long id = txId("S3");

        assertThatThrownBy(() -> categories.setSplit(id, List.of(part(groceries, "10.00"), part(shopping(), "10.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SPLIT_SUM_SHORT);
                    assertThat(e.row()).isZero();
                });
    }
}
