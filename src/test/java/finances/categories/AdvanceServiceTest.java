package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.AdvanceException.Reason;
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
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Advances and the repayments linked to them on a real migrated SQLite file, without the web layer (issue #156). Fictional data only. */
class AdvanceServiceTest {

    private JdbcClient jdbc;
    private AccountService accounts;
    private TransactionService transactions;
    private CategoryService categories;
    private IncomeService income;
    private AdvanceService advances;
    private Account everyday;
    private long eatingOut;
    private int references;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update();
        Clock clock = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, manager);
        categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), new TransferService(jdbc, clock, manager), 500);
        income = new IncomeService(jdbc, clock, accounts, transactions);
        advances = new AdvanceService(jdbc, clock, manager);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        eatingOut = categories.categories().stream().filter(c -> c.name().equals("Eating out")).findFirst().orElseThrow().id();
    }

    private long deliver(Account account, String day, long cents, String counterparty, String iban) {
        String reference = "ref-" + (++references);
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, cents, "EUR", counterparty, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ? and account_id = ?").params(reference, account.id()).query(Long.class).single();
    }

    private static SplitParts.Row advanced(String person, String amount) {
        return new SplitParts.Row("", person, amount, "");
    }

    /** A dinner of -90.00: Eating out 30.00, and 30.00 advanced for Robin Example and for Alex Sample. */
    private long dinner(String day) {
        long id = deliver(everyday, day, -9000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(eatingOut), "30.00", ""), advanced("Robin Example", "30.00"),
                advanced("Alex Sample", "")));
        return id;
    }

    private long advanceOf(long dinner, int position) {
        return categories.split(dinner).orElseThrow().advances().get(position - 1).id();
    }

    private long payback(String day, long cents) {
        return deliver(everyday, day, cents, "Robin Example", "NL80SHOP0000000102");
    }

    private static List<AdvanceService.Entry> entries(Object... pairs) {
        java.util.ArrayList<AdvanceService.Entry> list = new java.util.ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) {
            list.add(new AdvanceService.Entry(String.valueOf(pairs[i]), String.valueOf(pairs[i + 1])));
        }
        return list;
    }

    private void refused(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AdvanceException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private long settlements() {
        return jdbc.sql("select count(*) from advance_settlement").query(Long.class).single();
    }

    // ----- the list

    @Test
    void aNewAdvanceIsOpenForItsWholeSizeAndTheTotalIsTheSumOfTheOpenRests() {
        long dinner = dinner("2026-11-10");

        List<Advance> open = advances.open();

        assertThat(open).extracting(Advance::person).containsExactly("Robin Example", "Alex Sample");
        assertThat(open).extracting(Advance::sizeCents).containsExactly(3000L, 3000L);
        assertThat(open).extracting(Advance::openCents).containsExactly(3000L, 3000L);
        assertThat(open.getFirst().transactionId()).isEqualTo(dinner);
        assertThat(open.getFirst().counterparty()).isEqualTo("Corner Grocery");
        assertThat(advances.totalOwedCents()).isEqualTo(6000);
        assertThat(advances.repaid()).isEmpty();
    }

    @Test
    void advancesAreListedOldestFirst() {
        dinner("2026-11-20");
        long older = dinner("2026-11-05");

        assertThat(advances.open()).extracting(Advance::transactionId).startsWith(older, older);
        assertThat(advances.open()).extracting(Advance::booked).isSorted();
    }

    @Test
    void aPartlyRepaidAdvanceStaysListedWithTheRestAndASecondRepaymentClosesIt() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);

        advances.link(payback("2026-11-15", 2000), entries(robin, "20.00"));

        Advance partly = advances.open().getFirst();
        assertThat(partly.openCents()).isEqualTo(1000);
        assertThat(partly.sizeCents()).isEqualTo(3000);
        assertThat(partly.partlyRepaid()).isTrue();
        assertThat(partly.settlements()).extracting(Advance.Settlement::amountCents).containsExactly(2000L);
        assertThat(advances.totalOwedCents()).isEqualTo(4000);

        advances.link(payback("2026-11-18", 1000), entries(robin, "10.00"));

        assertThat(advances.open()).extracting(Advance::person).containsExactly("Alex Sample");
        assertThat(advances.repaid()).extracting(Advance::person).containsExactly("Robin Example");
        assertThat(advances.repaid().getFirst().settlements()).hasSize(2);
        assertThat(advances.totalOwedCents()).isEqualTo(3000);
    }

    @Test
    void oneRepaymentCanCloseSeveralAdvances() {
        long dinner = deliver(everyday, "2026-11-10", -8000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(dinner, List.of(new SplitParts.Row(String.valueOf(eatingOut), "30.00", ""), advanced("Robin Example", "30.00"),
                advanced("Alex Sample", "20.00")));
        long back = payback("2026-11-15", 5000);

        advances.link(back, entries(advanceOf(dinner, 1), "30.00", advanceOf(dinner, 2), "20.00"));

        assertThat(advances.open()).isEmpty();
        assertThat(advances.repaid()).hasSize(2);
        assertThat(advances.totalOwedCents()).isZero();
        assertThat(advances.linksOf(back)).extracting(AdvanceService.Link::amountCents).containsExactly(3000L, 2000L);
        assertThat(categories.storedSettlements()).hasSize(2);
    }

    @Test
    void savingAgainReplacesWhatTheRowPaidBackAndUnlinkingOpensTheAdvancesAgain() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 3000);
        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));

        advances.link(back, entries(advanceOf(dinner, 1), "10.00", advanceOf(dinner, 2), "20.00"));

        assertThat(advances.linksOf(back)).extracting(AdvanceService.Link::amountCents).containsExactly(1000L, 2000L);
        assertThat(advances.open()).extracting(Advance::openCents).containsExactly(2000L, 1000L);

        advances.unlink(back);

        assertThat(settlements()).isZero();
        assertThat(advances.open()).extracting(Advance::openCents).containsExactly(3000L, 3000L);
        advances.unlink(back);
    }

    @Test
    void theFormOffersTheRestWithoutWhatThisRowAlreadyPaysBack() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 3000);
        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));

        assertThat(advances.open()).extracting(Advance::person).containsExactly("Alex Sample");
        assertThat(advances.openFor(back)).extracting(Advance::person).containsExactly("Robin Example", "Alex Sample");
        assertThat(advances.openFor(back).getFirst().openCents()).isEqualTo(3000);
        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));
    }

    // ----- what is refused

    @Test
    void theAmountsMayBeLessThanTheIncomingAmountButNeverMore() {
        long dinner = dinner("2026-11-10");
        long back = deliver(everyday, "2026-11-15", 5000, "Robin Example", "NL80SHOP0000000102");

        assertThatThrownBy(() -> advances.link(back, entries(advanceOf(dinner, 1), "30.00", advanceOf(dinner, 2), "30.00")))
                .isInstanceOfSatisfying(AdvanceException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SUM_OVER);
                    assertThat(e.count()).isEqualTo(1000);
                });
        assertThat(settlements()).isZero();
        assertThat(advances.restOf(back)).as("nothing linked: all of it counts as it would").isEqualTo(5000);

        advances.link(back, entries(advanceOf(dinner, 1), "25.00", advanceOf(dinner, 2), "20.00"));

        assertThat(settlements()).isEqualTo(2);
        assertThat(advances.restOf(back)).as("50.00 came in, 45.00 pays back: 5.00 is left").isEqualTo(500);
        assertThat(advances.totalOwedCents()).isEqualTo(1500);

        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));

        assertThat(advances.restOf(back)).isEqualTo(2000);
        assertThat(settlements()).isEqualTo(1);

        advances.unlink(back);

        assertThat(settlements()).isZero();
        assertThat(advances.restOf(back)).isEqualTo(5000);
    }

    @Test
    void anAmountOverTheOpenRestIsRefused() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 3100);

        refused(Reason.MORE_THAN_OPEN, () -> advances.link(back, entries(advanceOf(dinner, 1), "31.00")));

        assertThat(settlements()).isZero();
    }

    @Test
    void theOpenRestAlsoLimitsASecondRepayment() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        advances.link(payback("2026-11-15", 2000), entries(robin, "20.00"));

        refused(Reason.MORE_THAN_OPEN, () -> advances.link(payback("2026-11-16", 1500), entries(robin, "15.00")));
    }

    @Test
    void nothingFilledAnUnreadableAmountADuplicateAndAnUnknownAdvanceAreRefused() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long back = payback("2026-11-15", 3000);

        refused(Reason.NOTHING_FILLED, () -> advances.link(back, entries(robin, "", advanceOf(dinner, 2), " ")));
        refused(Reason.AMOUNT_INVALID, () -> advances.link(back, entries(robin, "-30.00")));
        refused(Reason.AMOUNT_INVALID, () -> advances.link(back, entries(robin, "abc")));
        refused(Reason.AMOUNT_INVALID, () -> advances.link(back, entries(robin, "0.00")));
        refused(Reason.DUPLICATE_ADVANCE, () -> advances.link(back, entries(robin, "10.00", robin, "20.00")));
        refused(Reason.UNKNOWN_ADVANCE, () -> advances.link(back, entries(987654, "30.00")));
        refused(Reason.UNKNOWN_ADVANCE, () -> advances.link(back, entries("x", "30.00")));
        assertThat(settlements()).isZero();
    }

    @Test
    void aRowThatCannotBeARepaymentIsRefusedForItsReason() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        long outgoing = deliver(everyday, "2026-11-12", -3000, "Corner Grocery", "NL10SHOP0000000101");
        long fromOwnAccount = deliver(everyday, "2026-11-13", 3000, "Sam Voorbeeld", "NL24XMPL0000000002");
        long transfer = payback("2026-11-14", 3000);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        long withSplit = payback("2026-11-15", 3000);
        categories.setSplit(withSplit, List.of(new SplitParts.Row(String.valueOf(eatingOut), "10.00", ""), new SplitParts.Row(String.valueOf(eatingOut), "", "")));
        long withIncomeLink = payback("2026-11-16", 3000);
        income.unlink(withIncomeLink);
        long pending = deliverPending();

        refused(Reason.NOT_A_REPAYMENT, () -> advances.link(outgoing, entries(robin, "30.00")));
        refused(Reason.OWN_ACCOUNT, () -> advances.link(fromOwnAccount, entries(robin, "30.00")));
        refused(Reason.NOT_A_REPAYMENT, () -> advances.link(transfer, entries(robin, "30.00")));
        refused(Reason.HAS_SPLIT, () -> advances.link(withSplit, entries(robin, "30.00")));
        refused(Reason.HAS_INCOME_LINK, () -> advances.link(withIncomeLink, entries(robin, "30.00")));
        refused(Reason.NOT_A_REPAYMENT, () -> advances.link(pending, entries(robin, "30.00")));
        refused(Reason.NOT_FOUND, () -> advances.link(987654, entries(robin, "30.00")));
        assertThat(advances.refusal(outgoing)).contains(Reason.NOT_A_REPAYMENT);
        assertThat(advances.refusal(payback("2026-11-17", 3000))).isEmpty();
        assertThat(savings.iban()).isEqualTo("NL24XMPL0000000002");
        assertThat(settlements()).isZero();
        assertThat(categories.split(withSplit)).isPresent();
        assertThat(categories.split(dinner).orElseThrow().advances()).hasSize(2);
    }

    private long deliverPending() {
        String reference = "ref-" + (++references);
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse("2026-11-18"), null, 3000, "EUR", "Robin Example",
                "NL80SHOP0000000102", "Fictional payment", TransactionStatus.PENDING, reference, "raw")));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    @Test
    void aRowFromABusinessAccountCannotBeARepayment() {
        long dinner = dinner("2026-11-10");
        Account company = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        long back = deliver(company, "2026-11-15", 3000, "Example Client BV", "NL53SHOP0000000103");

        refused(Reason.NOT_A_REPAYMENT, () -> advances.link(back, entries(advanceOf(dinner, 1), "30.00")));
    }

    // ----- when a row becomes a transfer

    @Test
    void aRepaymentThatLaterBecomesATransferNoLongerLowersTheOpenRestAndComesBackWhenItIsNotOne() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 3000);
        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));
        assertThat(advances.open()).extracting(Advance::person).containsExactly("Alex Sample");

        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(back).update();

        assertThat(advances.open().getFirst().openCents()).isEqualTo(3000);
        assertThat(advances.totalOwedCents()).isEqualTo(6000);
        assertThat(advances.open().getFirst().settlements()).extracting(Advance.Settlement::counts).containsExactly(false);
        assertThat(settlements()).as("kept, not deleted").isEqualTo(1);

        jdbc.sql("update transactions set is_transfer = 0 where id = ?").param(back).update();

        assertThat(advances.totalOwedCents()).isEqualTo(3000);
    }

    @Test
    void anAdvanceWhoseTransactionBecomesATransferIsNotListedNotInTheTotalAndStillOnItsTransaction() {
        long dinner = dinner("2026-11-10");

        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(dinner).update();

        assertThat(advances.open()).isEmpty();
        assertThat(advances.advances()).isEmpty();
        assertThat(advances.totalOwedCents()).isZero();
        assertThat(advances.ofTransaction(dinner)).hasSize(2).allMatch(a -> !a.counted());
        assertThat(categories.split(dinner).orElseThrow().advances()).hasSize(2);
    }

    @Test
    void theRestOfAnAdvanceNeverGoesBelowZero() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long first = payback("2026-11-15", 3000);
        advances.link(first, entries(robin, "30.00"));
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(first).update();
        advances.link(payback("2026-11-16", 3000), entries(robin, "30.00"));

        jdbc.sql("update transactions set is_transfer = 0 where id = ?").param(first).update();

        assertThat(advances.repaid().getFirst().openCents()).isZero();
        assertThat(advances.totalOwedCents()).isEqualTo(3000);
    }

    // ----- the log

    @Test
    void linkingAndUnlinkingLogOnlyCountsAndARefusalNamesNoOne() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 3000);
        try (LogCapture log = LogCapture.open()) {
            advances.link(back, entries(advanceOf(dinner, 1), "30.00"));
            try {
                advances.link(back, entries(advanceOf(dinner, 2), "31.00"));
            } catch (AdvanceException e) {
                assertThat(e.getMessage()).doesNotContain("Robin", "Alex", "31", "30");
            }
            advances.unlink(back);

            String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
            assertThat(everything).contains("Linked money paid back to 1 advances").contains("Unlinked money paid back")
                    .doesNotContain("Robin", "Alex", "Corner", "30.00", "3000", "NL80SHOP0000000102", "NL10SHOP0000000101");
        }
    }

    // ----- writing off (issue #517)

    private long otherCategory() {
        return categories.categories().stream().filter(c -> c.id() != eatingOut && c.appliesTo(Scope.PRIVATE)).findFirst().orElseThrow().id();
    }

    @Test
    void aWrittenOffAdvanceOwesNothingAndIsListedAsWrittenOffWithWhatCountedAsSpending() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long other = otherCategory();

        advances.writeOff(robin, other);

        assertThat(advances.open()).extracting(Advance::person).containsExactly("Alex Sample");
        assertThat(advances.totalOwedCents()).isEqualTo(3000);
        assertThat(advances.repaid()).isEmpty();
        assertThat(advances.writtenOff()).singleElement().satisfies(a -> {
            assertThat(a.person()).isEqualTo("Robin Example");
            assertThat(a.writeOff().cents()).isEqualTo(3000);
            assertThat(a.writeOff().categoryId()).isEqualTo(other);
            assertThat(a.openCents()).isZero();
        });
    }

    @Test
    void aPartlyRepaidAdvanceIsWrittenOffForTheRestAndUndoBringsItBack() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        advances.link(payback("2026-11-20", 1000), entries(robin, "10.00"));

        advances.writeOff(robin, otherCategory());

        assertThat(advances.writtenOff()).singleElement().satisfies(a -> assertThat(a.writeOff().cents()).isEqualTo(2000));
        assertThat(advances.totalOwedCents()).isEqualTo(3000);

        advances.undoWriteOff(robin);

        assertThat(advances.writtenOff()).isEmpty();
        assertThat(advances.open()).extracting(Advance::openCents).containsExactly(2000L, 3000L);
        advances.undoWriteOff(robin); // nothing happens
    }

    @Test
    void linkingARepaymentToAWrittenOffAdvanceIsRefusedAndNothingIsStored() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        advances.writeOff(robin, otherCategory());

        refused(Reason.WRITTEN_OFF, () -> advances.link(payback("2026-11-20", 3000), entries(robin, "30.00")));

        assertThat(settlements()).isZero();
        assertThat(advances.openFor(payback("2026-11-21", 100))).extracting(Advance::id).doesNotContain(robin);
    }

    @Test
    void anAdvanceThatIsNotOpenAlreadyWrittenOffOrWithAnUnusableCategoryIsRefused() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long business = categories.add("Business only", Scope.BUSINESS).id();
        long archived = categories.add("Old", null).id();
        categories.archive(archived);

        refused(Reason.CATEGORY_INVALID, () -> advances.writeOff(robin, business));
        refused(Reason.CATEGORY_INVALID, () -> advances.writeOff(robin, archived));
        refused(Reason.CATEGORY_INVALID, () -> advances.writeOff(robin, 999999));
        refused(Reason.UNKNOWN_ADVANCE, () -> advances.writeOff(999999, otherCategory()));
        advances.writeOff(robin, otherCategory());
        refused(Reason.ALREADY_WRITTEN_OFF, () -> advances.writeOff(robin, otherCategory()));
        advances.link(payback("2026-11-20", 3000), entries(advanceOf(dinner, 2), "30.00"));
        refused(Reason.UNKNOWN_ADVANCE, () -> advances.writeOff(advanceOf(dinner, 2), otherCategory()));
        assertThat(jdbc.sql("select count(*) from advance_writeoff").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aSplitWithAWrittenOffAdvanceIsLockedUntilTheWriteOffIsUndone() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        advances.writeOff(robin, otherCategory());

        assertThatThrownBy(() -> categories.removeSplit(dinner)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.ADVANCE_SETTLED));

        advances.undoWriteOff(robin);
        categories.removeSplit(dinner);
    }

    @Test
    void aCategoryUsedByAWriteOffIsInUseAndIsMovedWhenMerged() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long used = categories.add("Gifts", null).id();
        long target = categories.add("Presents", null).id();
        advances.writeOff(robin, used);

        assertThat(categories.usage(used).unused()).isFalse();
        assertThatThrownBy(() -> categories.delete(used)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.IN_USE));

        categories.merge(used, target);

        assertThat(advances.writtenOff()).singleElement().satisfies(a -> assertThat(a.writeOff().categoryId()).isEqualTo(target));
    }

    @Test
    void writingOffLogsNoNameAmountOrCounterparty() {
        long dinner = dinner("2026-11-10");
        try (LogCapture log = LogCapture.open()) {
            advances.writeOff(advanceOf(dinner, 1), otherCategory());
            advances.undoWriteOff(advanceOf(dinner, 1));

            String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
            assertThat(everything).contains("Wrote off an advance").doesNotContain("Robin", "Alex", "Corner", "30.00", "3000", "NL10SHOP0000000101");
        }
    }

    @Test
    void aRepaymentLinkedForOnlyAPartStaysInTheReviewInboxAndAWhollyLinkedOneLeavesIt() {
        long dinner = dinner("2026-11-10");
        long back = deliver(everyday, "2026-11-15", 5000, "Robin Example", "NL80SHOP0000000102");
        String inbox = "select count(*) from transactions t where t.id = ? and " + TransactionService.REVIEW_INBOX_WHERE;

        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));
        assertThat(jdbc.sql(inbox).param(back).query(Long.class).single()).as("20.00 of it is still to be looked at").isEqualTo(1);

        advances.unlink(back);
        long whole = payback("2026-11-16", 3000);
        advances.link(whole, entries(advanceOf(dinner, 1), "30.00"));
        assertThat(jdbc.sql(inbox).param(whole).query(Long.class).single()).isZero();
    }

    @Test
    void savingARepaymentAgainKeepsItsLinkToAnAdvanceThatWasWrittenOffSince() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long alex = advanceOf(dinner, 2);
        long back = deliver(everyday, "2026-11-15", 3500, "Robin Example", "NL80SHOP0000000102");
        advances.link(back, entries(robin, "10.00"));
        advances.writeOff(robin, otherCategory());

        advances.link(back, entries(alex, "25.00"));

        assertThat(settlements()).as("both links stand").isEqualTo(2);
        assertThat(advances.writtenOff()).singleElement().satisfies(a -> assertThat(a.writeOff().cents()).isEqualTo(2000));
        refused(Reason.SUM_OVER, () -> advances.link(back, entries(alex, "26.00")));
        assertThat(settlements()).isEqualTo(2);
    }

    // ----- the advance of a refused amount (issue #708)

    private void refusedForAdvance(Reason reason, Long advance, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AdvanceException.class, e -> {
            assertThat(e.reason()).isEqualTo(reason);
            assertThat(e.advanceId()).isEqualTo(advance);
            assertThat(e.getMessage()).isEqualTo("refused: " + reason);
        });
    }

    @Test
    void aRefusedAmountNamesTheAdvanceItWasTypedFor() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long alex = advanceOf(dinner, 2);
        long back = payback("2026-11-15", 6000);

        refusedForAdvance(Reason.AMOUNT_INVALID, alex, () -> advances.link(back, entries(robin, "10.00", alex, "-1.00")));
        refusedForAdvance(Reason.AMOUNT_INVALID, alex, () -> advances.link(back, entries(robin, "10.00", alex, "abc")));
        refusedForAdvance(Reason.MORE_THAN_OPEN, alex, () -> advances.link(back, entries(robin, "10.00", alex, "99.00")));
    }

    @Test
    void aRefusalAboutNoSingleAmountNamesNoAdvance() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long alex = advanceOf(dinner, 2);
        long back = payback("2026-11-15", 3000);

        refusedForAdvance(Reason.NOTHING_FILLED, null, () -> advances.link(back, entries(robin, "", alex, " ")));
        refusedForAdvance(Reason.SUM_OVER, null, () -> advances.link(back, entries(robin, "30.00", alex, "30.00")));
        refusedForAdvance(Reason.DUPLICATE_ADVANCE, null, () -> advances.link(back, entries(robin, "10.00", robin, "20.00")));
        refusedForAdvance(Reason.UNKNOWN_ADVANCE, null, () -> advances.link(back, entries(987654, "30.00")));
    }
}
