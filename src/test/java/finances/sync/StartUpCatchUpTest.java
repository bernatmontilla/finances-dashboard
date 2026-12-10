package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.Account;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostCatchUp;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.categories.CategoryService;
import finances.money.Money;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

/**
 * What is caught up once at start-up (issue #378): the clean fields, transfers and categories, then fixed-cost matching and proposals, in
 * that order, so a command-line restore (made while the service was stopped) shows its paid charges as paid without a sync. Fictional
 * data only.
 */
class StartUpCatchUpTest {

    private static final String ENERGY_IBAN = "NL10SHOP0000000101";
    private static final String GROCERY_IBAN = "NL80SHOP0000000102";

    @TempDir
    Path folder;

    BankHarness h;
    Account current;
    LocalDate lastMonth15;
    LocalDate monthBefore15;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        current = h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        YearMonth thisMonth = YearMonth.from(h.accounts.today());
        lastMonth15 = thisMonth.minusMonths(1).atDay(15);
        monthBefore15 = thisMonth.minusMonths(2).atDay(15);
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private StartUpCatchUp real() {
        return new StartUpCatchUp(h.categories, new FixedCostCatchUp(h.fixedCosts, h.proposals, h.incomeProposals));
    }

    private FixedCost energy() {
        return h.fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("12.34"), Rhythm.MONTHLY, monthBefore15, "Example Energy", ENERGY_IBAN,
                null);
    }

    /** A booked payment written straight to the database, as a restore leaves it: nothing has matched it. */
    private long pay(LocalDate day, String reference, long cents, String name, String iban) {
        return h.jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, counterparty_name, counterparty_iban, description, status, "
                        + "source, fingerprint, occurrence, reference, raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, ?, 'Fictional payment', "
                        + "'booked', 'csv', ?, 1, ?, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z') returning id")
                .params(current.id(), day.toString(), cents, name, iban, "f" + reference, reference).query(Long.class).single();
    }

    private int count(String table) {
        return h.jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }

    @Test
    void theStepsRunInOrder() {
        CategoryService categories = mock(CategoryService.class);
        FixedCostCatchUp fixedCosts = mock(FixedCostCatchUp.class);

        new StartUpCatchUp(categories, fixedCosts).runOnce();

        InOrder order = inOrder(categories, fixedCosts);
        order.verify(categories).startUpPass();
        order.verify(fixedCosts).afterChange();
    }

    @Test
    void aFailingFirstPassStillRunsTheFixedCostStepsAndLogsOnlyTheClass() {
        CategoryService categories = mock(CategoryService.class);
        FixedCostCatchUp fixedCosts = mock(FixedCostCatchUp.class);
        doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Energy")).when(categories).startUpPass();
        Logger logger = (Logger) LoggerFactory.getLogger(StartUpCatchUp.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new StartUpCatchUp(categories, fixedCosts).runOnce();

            org.mockito.Mockito.verify(fixedCosts).afterChange();
            assertThat(appender.list).singleElement().satisfies(e -> {
                assertThat(e.getLevel()).isEqualTo(Level.WARN);
                assertThat(e.getFormattedMessage()).isEqualTo("The start-up pass failed: IllegalStateException");
                assertThat(e.getFormattedMessage()).doesNotContain("NL51").doesNotContain("12.34").doesNotContain("Example Energy");
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void aCommandLineRestoreGetsItsPaymentsMatchedWithoutASync() {
        FixedCost cost = energy();
        long paid = pay(lastMonth15, "R1", -1234, "Example Energy", ENERGY_IBAN);
        assertThat(count("fixed_cost_match")).as("what a command-line restore leaves behind").isZero();

        real().runOnce();

        assertThat(count("fixed_cost_match")).isEqualTo(1);
        assertThat(h.jdbc.sql("select transaction_id from fixed_cost_match where fixed_cost_id = ? and month = ?")
                .params(cost.id(), YearMonth.from(lastMonth15).toString()).query(Long.class).single()).isEqualTo(paid);
    }

    @Test
    void theCleanFieldsAreDerivedByTheOnePassAndNotByAThreadOfTheCleaningService() {
        long paid = pay(lastMonth15, "C1", -1234, "Example Energy", ENERGY_IBAN);
        assertThat(h.jdbc.sql("select clean_version from transactions where id = ?").params(paid).query(Integer.class).optional())
                .as("a restored row has no clean fields yet").isEmpty();

        real().runOnce();

        assertThat(h.jdbc.sql("select clean_version from transactions where id = ?").params(paid).query(Integer.class).single()).isNotNull();
    }

    @Test
    void aSecondPassStoresNothingTwice() {
        energy();
        pay(lastMonth15, "D1", -1234, "Example Energy", ENERGY_IBAN);
        for (int back = 1; back <= 6; back++) {
            pay(YearMonth.from(h.accounts.today()).minusMonths(back).atDay(25), "G" + back, -10000, "Corner Grocery", GROCERY_IBAN);
        }
        real().runOnce();
        List<Long> proposalIds = h.jdbc.sql("select id from fixed_cost_proposal order by id").query(Long.class).list();
        int links = count("fixed_cost_match");
        assertThat(proposalIds).hasSize(1);

        real().runOnce();

        assertThat(count("fixed_cost_match")).isEqualTo(links);
        assertThat(h.jdbc.sql("select id from fixed_cost_proposal order by id").query(Long.class).list()).isEqualTo(proposalIds);
    }

    @Test
    void anUntickedAndASkippedMonthStayUnlinked() {
        FixedCost unticked = energy();
        FixedCost skipped = h.fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("12.34"), Rhythm.MONTHLY, monthBefore15, "Example Telecom",
                "NL53SHOP0000000103", null);
        pay(lastMonth15, "U1", -1234, "Example Energy", ENERGY_IBAN);
        pay(lastMonth15, "U2", -1234, "Example Telecom", "NL53SHOP0000000103");
        String month = YearMonth.from(lastMonth15).toString();
        h.jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, ?, '2026-06-16T10:00:00Z')").params(unticked.id(), month)
                .update();
        h.jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, ?, '2026-06-16T10:00:00Z')").params(skipped.id(), month)
                .update();

        real().runOnce();

        assertThat(count("fixed_cost_match")).as("the owner's choices win").isZero();
    }

    @Test
    void repeatingChargesGetOneProposalAndARejectedCounterpartyGetsNone() {
        YearMonth thisMonth = YearMonth.from(h.accounts.today());
        for (int back = 1; back <= 6; back++) {
            pay(thisMonth.minusMonths(back).atDay(25), "G" + back, -10000, "Corner Grocery", GROCERY_IBAN);
        }

        real().runOnce();

        assertThat(count("fixed_cost_proposal")).isEqualTo(1);

        h.jdbc.sql("delete from fixed_cost_proposal_charge").update();
        h.jdbc.sql("delete from fixed_cost_proposal").update();
        h.jdbc.sql("insert into fixed_cost_rejection (scope, counterparty_iban, name_key, name, amount_cents, rejected_at) "
                + "values ('private', ?, 'corner grocery', 'Corner Grocery', 10000, '2026-06-16T10:00:00Z')").params(GROCERY_IBAN).update();

        real().runOnce();

        assertThat(count("fixed_cost_proposal")).as("the owner rejected it").isZero();
    }

    @Test
    void theApplicationReadyEventStartsOneDaemonThreadWithTheNameThePageTestsJoin() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Thread> seen = new java.util.concurrent.atomic.AtomicReference<>();
        CategoryService categories = mock(CategoryService.class);
        org.mockito.Mockito.doAnswer(call -> {
            seen.set(Thread.currentThread());
            return null;
        }).when(categories).startUpPass();

        new StartUpCatchUp(categories, mock(FixedCostCatchUp.class)).start();

        for (int i = 0; i < 200 && seen.get() == null; i++) {
            Thread.sleep(25);
        }
        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().getName()).isEqualTo("categorise-transactions");
        assertThat(seen.get().isDaemon()).isTrue();
        Thread.sleep(100);
        org.mockito.Mockito.verify(categories, org.mockito.Mockito.times(1)).startUpPass();
    }

    @Test
    void switchedOffTheApplicationReadyEventStartsNoThread() throws Exception {
        CategoryService categories = mock(CategoryService.class);
        FixedCostCatchUp fixedCosts = mock(FixedCostCatchUp.class);

        new StartUpCatchUp(categories, fixedCosts, false).start();

        Thread.sleep(200);
        org.mockito.Mockito.verifyNoInteractions(categories, fixedCosts);
    }
}
