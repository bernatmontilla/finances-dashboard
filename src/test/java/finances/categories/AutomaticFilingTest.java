package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Removal;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * Filing payments to a familiar payee automatically (docs/decisions/file-familiar-payments.md), on a real migrated SQLite file. Fictional data only.
 */
class AutomaticFilingTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    /** Every reading is a second later, so each action of the owner has a moment of its own, as with a real clock. */
    private static final class Ticking extends Clock {
        private Instant now = Instant.parse("2026-11-15T10:00:00Z");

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
            now = now.plusSeconds(1);
            return now;
        }
    }

    private JdbcClient jdbc;
    private AccountService accounts;
    private TransactionService transactions;
    private CategoryService categories;
    private Account everyday;
    private Account company;
    private long groceries;
    private long shopping;
    private long eatingOut;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2026-10-01' where id = 1").update();
        Clock clock = new Ticking();
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, manager);
        // A small batch, so every test also goes over a batch border.
        categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), new TransferService(jdbc, clock, manager), 2);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        groceries = id("Groceries");
        shopping = id("Shopping");
        eatingOut = id("Eating out");
    }

    private long id(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private void deliver(Account account, String reference, long cents, String counterparty, LocalDate day) {
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(day, null, cents, "EUR", counterparty, null, "Card " + reference,
                TransactionStatus.BOOKED, reference, "raw")));
    }

    private void pay(String reference, String counterparty) {
        deliver(everyday, reference, -1234, counterparty, DAY);
    }

    private long tx(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private String shown(String reference) {
        Assignment a = categories.assignment(tx(reference));
        return (a.has() ? a.categoryName() : "-") + "|" + a.how();
    }

    /** Corner Grocery is familiar: Groceries was chosen for A1 and, in another action, for A2. */
    private void familiarGrocery() {
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("A1"), groceries);
        categories.setHand(tx("A2"), groceries);
    }

    @Test
    void afterTwoEqualChoicesALaterPaymentIsFiledAndLeavesTheInbox() {
        familiarGrocery();
        pay("NEW", "CORNER  GROCERY");
        pay("OTHER", "Example Gym");
        assertThat(categories.categoriseNew()).as("the rows the rules looked at").isEqualTo(2);
        assertThat(shown("NEW")).isEqualTo("Groceries|FILED");
        assertThat(shown("OTHER")).isEqualTo("-|NONE");
        assertThat(transactions.reviewInbox(0).items()).extracting(Transaction::id).containsExactly(tx("OTHER"));
        assertThat(jdbc.sql("select count(*) from transaction_category").query(Long.class).single()).as("filing is never stored as a choice of the owner").isEqualTo(2);
        assertThat(categories.categoriseNew()).as("again: nothing to do").isZero();
        assertThat(shown("NEW")).isEqualTo("Groceries|FILED");
    }

    @Test
    void oneChoiceIsNotEnoughAndAnAutomaticFilingIsNoChoice() {
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("A1"), groceries);
        categories.categoriseNew();
        assertThat(shown("A2")).isEqualTo("-|NONE");
        categories.setHand(tx("A1"), groceries);
        categories.categoriseNew();
        assertThat(shown("A2")).as("the same payment set again is one choice").isEqualTo("-|NONE");
    }

    @Test
    void theSecondChoiceFilesWhatAlreadyWaitsInTheInbox() {
        pay("W1", "Corner Grocery");
        pay("W2", "Corner Grocery");
        pay("W3", "Corner Grocery");
        deliver(everyday, "OLD", -500, "Corner Grocery", LocalDate.of(2026, 9, 1));
        familiarGrocery();
        assertThat(List.of(shown("W1"), shown("W2"), shown("W3"))).containsOnly("Groceries|FILED");
        assertThat(shown("OLD")).as("a payment from before the inbox starts is left alone").isEqualTo("-|NONE");
    }

    @Test
    void aGroupSetInOneActionIsOneChoice() {
        pay("G1", "Corner Grocery");
        pay("G2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHandForCounterparty(tx("G1"), List.of(tx("G1"), tx("G2")), groceries);
        pay("N1", "Corner Grocery");
        pay("N2", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("N1")).isEqualTo("-|NONE");
        Map<Long, Long> picks = new LinkedHashMap<>();
        picks.put(tx("N1"), groceries);
        categories.acceptSuggestions(picks);
        assertThat(shown("N2")).as("accepting a suggestion is the second choice").isEqualTo("Groceries|FILED");
    }

    @Test
    void aCorrectionWinsAndStopsTheFilingUntilTwoChoicesAgreeAgain() {
        familiarGrocery();
        pay("B1", "Corner Grocery");
        pay("B2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("B1"), shopping);
        assertThat(shown("B1")).isEqualTo("Shopping|HAND");
        assertThat(shown("B2")).as("what was filed before stays").isEqualTo("Groceries|FILED");
        pay("C1", "Corner Grocery");
        pay("C2", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("C1")).as("the app asks again").isEqualTo("-|NONE");
        categories.setHand(tx("C1"), shopping);
        assertThat(shown("C2")).isEqualTo("Shopping|FILED");
        assertThat(shown("B2")).isEqualTo("Groceries|FILED");
    }

    @Test
    void noCategoryOrLeftUncategorisedStopsIt() {
        familiarGrocery();
        pay("B1", "Corner Grocery");
        categories.categoriseNew();
        categories.setNone(tx("B1"));
        assertThat(shown("B1")).isEqualTo("-|NONE_BY_HAND");
        pay("C1", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("C1")).isEqualTo("-|NONE");
        categories.setHand(tx("C1"), groceries);
        pay("D1", "Corner Grocery");
        categories.categoriseNew();
        categories.skip(tx("D1"));
        pay("D2", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("D2")).isEqualTo("-|NONE");
    }

    @Test
    void onlyBookedMoneyOutToANamedPayeeOfTheSameScopeIsFiled() {
        familiarGrocery();
        deliver(everyday, "REFUND", 500, "Corner Grocery", DAY);
        deliver(company, "COMPANY", -500, "Corner Grocery", DAY);
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(DAY, null, -700, "EUR", "Corner Grocery", null, "Card pending",
                TransactionStatus.PENDING, "PENDING", "raw")));
        categories.categoriseNew();
        assertThat(List.of(shown("REFUND"), shown("COMPANY"), shown("PENDING"))).as("money in would become a refund instead of income").containsOnly("-|NONE");

        // A name that is only generic words is no payee, the same test as for a rule.
        for (String reference : List.of("P1", "P2", "P3")) {
            pay(reference, "Payment");
        }
        categories.categoriseNew();
        categories.setHand(tx("P1"), eatingOut);
        categories.setHand(tx("P2"), eatingOut);
        categories.categoriseNew();
        assertThat(shown("P3")).isEqualTo("-|NONE");
    }

    @Test
    void aPrivateExpenseFromTheBookkeepingToolIsFiledLikeAnyPayment() {
        familiarGrocery();
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(DAY, null, -900, "EUR", "Corner Grocery", null, "Expense",
                TransactionStatus.BOOKED, "K1", "raw")), DAY.withDayOfMonth(1), Removal.GUARDED);
        categories.categoriseNew();
        assertThat(shown("K1")).isEqualTo("Groceries|FILED");
    }

    @Test
    void aChoiceForMoneyInOrUnderASplitDoesNotCount() {
        deliver(everyday, "R1", 500, "Corner Grocery", DAY);
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        pay("A3", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("R1"), groceries);
        categories.setHand(tx("A1"), groceries);
        assertThat(shown("A3")).isEqualTo("-|NONE");
        categories.setSplit(tx("A1"), List.of(new SplitParts.Row(String.valueOf(groceries), "", "10.00", ""),
                new SplitParts.Row(String.valueOf(shopping), "", "", "")));
        categories.setHand(tx("A2"), groceries);
        assertThat(shown("A3")).isEqualTo("-|NONE");
    }

    @Test
    void anArchivedCategoryIsNotFiledUnder() {
        familiarGrocery();
        categories.archive(groceries);
        pay("NEW", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("NEW")).isEqualTo("-|NONE");
    }

    @Test
    void aRuleComesFirstAndApplyingTheRulesKeepsWhatWasFiled() {
        familiarGrocery();
        pay("B1", "Corner Grocery");
        categories.categoriseNew();
        assertThat(categories.preview().removed()).as("applying the rules would not take it away").isZero();
        assertThat(categories.apply(categories.preview().fingerprint()).changed()).isZero();
        assertThat(shown("B1")).isEqualTo("Groceries|FILED");

        categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, eatingOut));
        pay("B2", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("B2")).isEqualTo("Eating out|RULE");
        assertThat(shown("B1")).isEqualTo("Groceries|FILED");
        categories.apply(categories.preview().fingerprint());
        assertThat(shown("B1")).isEqualTo("Eating out|RULE");
    }

    @Test
    void aRowThatARuleMatchesIsLeftToTheRulesAlsoBeforeTheyAreApplied() {
        pay("W1", "Corner Grocery");
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("A1"), groceries);
        categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, eatingOut));
        categories.setHand(tx("A2"), groceries);
        categories.categoriseNew();
        assertThat(shown("W1")).as("the rule is not applied yet, and filing does not go against it").isEqualTo("-|NONE");
        assertThat(categories.familiar(tx("A2"))).as("later payments follow the rule").isFalse();
        categories.apply(categories.preview().fingerprint());
        assertThat(shown("W1")).isEqualTo("Eating out|RULE");
    }

    @Test
    void whatADeletedRuleLeavesWithoutACategoryIsFiledWhenThePayeeIsFamiliar() {
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("A1"), groceries);
        categories.setHand(tx("A2"), groceries);
        long rule = categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, eatingOut)).id();
        pay("B1", "Corner Grocery");
        categories.categoriseNew();
        assertThat(shown("B1")).isEqualTo("Eating out|RULE");
        categories.deleteRule(rule);
        categories.categoriseNew();
        assertThat(shown("B1")).isEqualTo("Groceries|FILED");
    }

    @Test
    void aFiledPaymentKeepsItsCategoryWhenItIsLookedAtAgain() {
        familiarGrocery();
        pay("B1", "Corner Grocery");
        categories.categoriseNew();
        jdbc.sql("update review_inbox_start set start_date = '2026-11-01' where id = 1").update();
        jdbc.sql("update transactions set clean_counterparty = 'Corner Grocery Store', rules_checked = 0 where reference = 'B1'").update();
        categories.categoriseNew();
        assertThat(shown("B1")).as("a tidied name does not empty a past month").isEqualTo("Groceries|FILED");
        jdbc.sql("update account set scope = 'business' where id = ?").param(everyday.id()).update();
        jdbc.sql("update transactions set rules_checked = 0 where reference = 'B1'").update();
        categories.categoriseNew();
        assertThat(shown("B1")).as("Groceries is a private category").isEqualTo("-|NONE");
    }

    @Test
    void takingACorrectionAwayFilesItAgain() {
        familiarGrocery();
        pay("B1", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("B1"), shopping);
        categories.removeHand(tx("B1"));
        assertThat(shown("B1")).isEqualTo("Groceries|FILED");
        categories.setNone(tx("B1"));
        categories.removeHand(tx("B1"));
        assertThat(shown("B1")).as("after \"no category\" too: the two newest choices agree again").isEqualTo("Groceries|FILED");
    }

    @Test
    void aFiledPaymentCountsInItsCategoryAndCanBeListed() {
        familiarGrocery();
        pay("B1", "Corner Grocery");
        pay("B2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("B2"), shopping);
        TransactionFilter filed = new TransactionFilter(null, null, null, null, null, null, null, null, TransactionFilter.FILED);
        assertThat(transactions.search(filed, 0).items()).extracting(Transaction::id).containsExactly(tx("B1"));
        assertThat(transactions.totals(filed).outgoing().cents()).isEqualTo(-1234);
        assertThat(transactions.filedCount()).isEqualTo(1);
        assertThat(transactions.filed(5)).extracting(Transaction::id).containsExactly(tx("B1"));
        assertThat(categories.familiar(tx("A1"))).as("the newest two choices are Shopping and Groceries").isFalse();
    }

    @Test
    void familiarSaysWhetherLaterPaymentsAreFiled() {
        pay("A1", "Corner Grocery");
        pay("A2", "Corner Grocery");
        categories.categoriseNew();
        categories.setHand(tx("A1"), groceries);
        assertThat(categories.familiar(tx("A1"))).isFalse();
        categories.setHand(tx("A2"), groceries);
        assertThat(categories.familiar(tx("A2"))).isTrue();
        assertThat(categories.familiar(999_999)).isFalse();
    }

    @Test
    void theLogHoldsACountOnly() {
        try (LogCapture log = LogCapture.open()) {
            familiarGrocery();
            pay("B1", "Corner Grocery");
            categories.categoriseNew();
            String text = log.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n"));
            assertThat(text).contains("Filed 1 transactions automatically").doesNotContainIgnoringCase("grocer").doesNotContain("1234");
        }
    }
}
