package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Removal;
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
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * A rule condition on the {@code category_hint} of a private expense from the bookkeeping tool (issue #171), on a real migrated SQLite file.
 * Fictional data only.
 */
class CategoryHintRuleTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    /** Runs {@code beforeBegin} just before the write transaction with the number {@code fireAt} begins. */
    private static final class HookedManager extends DataSourceTransactionManager {
        int begun;
        int fireAt = -1;
        Runnable beforeBegin;

        HookedManager(SQLiteDataSource dataSource) {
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
    }

    private JdbcClient jdbc;
    private HookedManager manager;
    private TransactionService transactions;
    private CategoryService categories;
    private Account everyday;
    private Account bookkeeping;
    private long groceries;
    private long energy;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
        manager = new HookedManager(dataSource);
        AccountService accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        categories = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), new TransferService(jdbc, CLOCK, manager), 500);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        bookkeeping = accounts.ensureBookkeepingAccount();
        groceries = id("Groceries");
        energy = id("Energy");
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private CategoryService.RuleInput rule(String counterparty, String words, String hint, long category) {
        return new CategoryService.RuleInput(counterparty, null, words, null, null, null, category, hint);
    }

    /** The expenses the tool reports now: a delivery is the whole list, and one that would remove them all is held (decision 117). */
    private final java.util.Map<String, DeliveredTransaction> reported = new java.util.LinkedHashMap<>();

    /** An expense as the bookkeeping tool delivers it: the stored {@code raw} is the expense object as JSON. */
    private void expense(String reference, String counterparty, String hint) {
        String raw = hint == null ? "{\"reference\":\"" + reference + "\"}" : "{\"reference\":\"" + reference + "\",\"category_hint\":\"" + hint + "\"}";
        reported.put(reference, new DeliveredTransaction(DAY, null, -9000, "EUR", counterparty, null, "Expense", TransactionStatus.BOOKED, reference, raw));
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.copyOf(reported.values()), DAY.withDayOfMonth(1), Removal.GUARDED);
    }

    private void csvRow(String reference, String counterparty) {
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(DAY, null, -9000, "EUR", counterparty, "NL10SHOP0000000101",
                "Expense", TransactionStatus.BOOKED, reference, "not json at all")));
    }

    private long txId(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private String shown(String reference) {
        Assignment a = categories.assignment(txId(reference));
        return (a.has() ? a.categoryName() : "-") + "|" + a.how();
    }

    private int checked(String reference) {
        return jdbc.sql("select rules_checked from transactions where id = ?").param(txId(reference)).query(Integer.class).single();
    }

    @Test
    void aRuleWithOnlyAHintIsRefusedAndNothingIsStored() {
        assertThatThrownBy(() -> categories.addRule(rule(null, null, "groceries", groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(Reason.NO_MATCH_FIELD));

        assertThat(categories.rules()).isEmpty();
    }

    @Test
    void aHintIsStoredFoldedABlankOneAsNullAndOneOverAHundredCharactersIsRefused() {
        CategoryRule folded = categories.addRule(rule("Corner Grocery", null, "  Fresh   FOOD ", groceries));
        CategoryRule blank = categories.addRule(rule("Example Energy", null, "   ", energy));

        assertThat(folded.categoryHint()).isEqualTo("fresh food");
        assertThat(blank.categoryHint()).isNull();
        assertThatThrownBy(() -> categories.addRule(rule("Corner Grocery", null, "x".repeat(101), groceries)))
                .isInstanceOfSatisfying(CategoryException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.TEXT_TOO_LONG);
                    assertThat(e.field()).isEqualTo("hint");
                });
        assertThat(categories.rules()).hasSize(2);
    }

    @Test
    void updatingARuleKeepsOrClearsTheHint() {
        CategoryRule saved = categories.addRule(rule("Corner Grocery", null, "groceries", groceries));

        assertThat(categories.updateRule(saved.id(), rule("Corner Grocery", null, "Household", groceries)).categoryHint()).isEqualTo("household");
        assertThat(categories.updateRule(saved.id(), rule("Corner Grocery", null, "", groceries)).categoryHint()).isNull();
    }

    @Test
    void aDeliveredExpenseWithTheHintGetsTheRulesCategoryButACsvRowWithTheSameCounterpartyDoesNot() {
        categories.addRule(rule("Corner Grocery", null, "Groceries", groceries));
        expense("K1", "Corner Grocery", "groceries");
        expense("K2", "Corner Grocery", "household");
        expense("K3", "Corner Grocery", null);
        csvRow("C1", "Corner Grocery");

        assertThat(categories.categoriseNew()).isEqualTo(4);

        assertThat(shown("K1")).isEqualTo("Groceries|RULE");
        assertThat(shown("K2")).isEqualTo("-|NONE");
        assertThat(shown("K3")).isEqualTo("-|NONE");
        assertThat(shown("C1")).isEqualTo("-|NONE");
    }

    @Test
    void aRuleWithoutAHintStillCatchesEveryRowWhateverItsHint() {
        categories.addRule(rule("Corner Grocery", null, null, groceries));
        expense("K1", "Corner Grocery", "household");
        csvRow("C1", "Corner Grocery");

        categories.categoriseNew();

        assertThat(shown("K1")).isEqualTo("Groceries|RULE");
        assertThat(shown("C1")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aChangedHintSetsTheRowBackAndTheNextPassRemovesTheCategoryTheHintRuleGave() {
        categories.addRule(rule("Corner Grocery", null, "groceries", groceries));
        expense("K1", "Corner Grocery", "groceries");
        categories.categoriseNew();
        assertThat(shown("K1")).isEqualTo("Groceries|RULE");

        expense("K1", "Corner Grocery", "household");

        assertThat(checked("K1")).isZero();
        categories.categoriseNew();
        assertThat(shown("K1")).isEqualTo("-|NONE");
    }

    @Test
    void aDeliveryWithTheSameHintOrADifferentFieldOnlySetsNothingBack() {
        categories.addRule(rule("Corner Grocery", null, "groceries", groceries));
        expense("K1", "Corner Grocery", "groceries");
        categories.categoriseNew();

        expense("K1", "Corner Grocery", "groceries");

        assertThat(checked("K1")).isEqualTo(1);
        assertThat(shown("K1")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aHintAppearingOrDisappearingAlsoSetsTheRowBack() {
        categories.addRule(rule("Corner Grocery", null, "groceries", groceries));
        expense("K1", "Corner Grocery", null);
        categories.categoriseNew();
        assertThat(shown("K1")).isEqualTo("-|NONE");

        expense("K1", "Corner Grocery", "groceries");

        assertThat(checked("K1")).isZero();
        categories.categoriseNew();
        assertThat(shown("K1")).isEqualTo("Groceries|RULE");
    }

    @Test
    void aHandChoiceIsNeverReplacedByAChangedHintAndANoCategoryRowIsNotSetBack() {
        categories.addRule(rule("Corner Grocery", null, "groceries", groceries));
        expense("K1", "Corner Grocery", "household");
        expense("K2", "Corner Grocery", "household");
        categories.categoriseNew();
        categories.setHand(txId("K1"), energy);
        categories.setNone(txId("K2"));

        expense("K1", "Corner Grocery", "groceries");
        expense("K2", "Corner Grocery", "groceries");
        categories.categoriseNew();

        assertThat(shown("K1")).isEqualTo("Energy|HAND");
        assertThat(shown("K2")).isEqualTo("-|NONE_BY_HAND");
        assertThat(checked("K2")).isEqualTo(1);
    }

    @Test
    void theWriteOfCategoriseNewIsBoundToTheHintItRead() {
        categories.addRule(rule("Corner Grocery", null, "groceries", groceries));
        expense("K1", "Corner Grocery", "groceries");
        manager.fireAt = manager.begun + 1;
        manager.beforeBegin = () -> jdbc.sql("update transactions set raw = ? where reference = 'K1'")
                .param("{\"reference\":\"K1\",\"category_hint\":\"household\"}").update();

        int written = categories.categoriseNew();

        assertThat(written).isZero();
        assertThat(checked("K1")).isZero();
        assertThat(categories.categoriseNew()).isEqualTo(1);
        assertThat(shown("K1")).isEqualTo("-|NONE");
    }

    @Test
    void aDamagedRawOfABookkeepingRowGivesNoHintAndStopsNothing() {
        categories.addRule(rule("Corner Grocery", null, "groceries", groceries));
        expense("K1", "Corner Grocery", "groceries");
        expense("K2", "Corner Grocery", "groceries");
        jdbc.sql("update transactions set raw = '{damaged' where reference = 'K2'").update();

        assertThat(categories.categoriseNew()).isEqualTo(2);

        assertThat(shown("K1")).isEqualTo("Groceries|RULE");
        assertThat(shown("K2")).isEqualTo("-|NONE");
    }
    // ----- the hint pre-filled in an offered rule (issue #589)

    @Test
    void aRuleOfferedFromABookkeepingRowWithAHintCarriesTheHintAndCatchesOnlyRowsWithThatHint() {
        expense("K1", "Corner Grocery", "Fresh Food");
        expense("K2", "Corner Grocery", "fresh food");
        expense("K3", "Corner Grocery", "pet food");
        expense("K4", "Corner Grocery", null);
        categories.setHand(txId("K1"), groceries);

        RuleOffer offer = categories.offer(txId("K1")).orElseThrow();

        assertThat(offer.hint()).isEqualTo("Fresh Food");
        assertThat(offer.counterparty()).isEqualTo("Corner Grocery");
        assertThat(categories.countCaught(offer.toInput(), txId("K1")).count()).isEqualTo(1);
        assertThat(categories.rememberRule(offer.toInput(), txId("K1"))).isEqualTo(1);
        assertThat(categories.rules()).singleElement().satisfies(r -> assertThat(r.categoryHint()).isEqualTo("fresh food"));
        assertThat(shown("K2")).isEqualTo("Groceries|RULE");
        assertThat(shown("K3")).isEqualTo("-|NONE");
        assertThat(shown("K4")).isEqualTo("-|NONE");
    }

    @Test
    void aRuleOfferedFromARowWithoutAHintHasNoHint() {
        expense("K1", "Corner Grocery", null);
        csvRow("C1", "Corner Grocery");
        categories.setHand(txId("K1"), groceries);
        categories.setHand(txId("C1"), groceries);

        assertThat(categories.offer(txId("K1")).orElseThrow().hint()).isNull();
        assertThat(categories.offer(txId("C1")).orElseThrow().hint()).isNull();
    }
}
