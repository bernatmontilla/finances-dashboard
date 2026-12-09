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
import java.time.YearMonth;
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
    private SpendingService spending;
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
        spending = new SpendingService(jdbc, income);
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

    // ----- picking the incoming row from an advance (issue #519)

    @Test
    void candidatesAreTheIncomingRowsThatCouldHavePaidTheAdvanceBackNewestFirst() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long early = payback("2026-11-09", 1000); // before the advance was paid
        long first = payback("2026-11-12", 3000);
        long second = payback("2026-11-15", 2000);
        long outgoing = deliver(everyday, "2026-11-16", -500, "Corner Grocery", "NL10SHOP0000000101");
        Account savings = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        long own = deliver(everyday, "2026-11-17", 4000, "Sam Voorbeeld", "NL24XMPL0000000002");
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        long businessIn = deliver(business, "2026-11-18", 4000, "Example Client BV", "NL53SHOP0000000103");
        long linked = payback("2026-11-19", 3000);
        advances.link(linked, entries(advanceOf(dinner, 2), "30.00"));
        long split = payback("2026-11-20", 3000);
        categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(eatingOut), "10.00", ""), new SplitParts.Row(String.valueOf(eatingOut), "", "")));
        long withIncomeLink = payback("2026-11-21", 3000);
        jdbc.sql("insert into income_choice (transaction_id, source_id, month, chosen_at) values (?, null, null, '2026-11-22T10:00:00Z')")
                .param(withIncomeLink).update();

        List<AdvanceService.Candidate> candidates = advances.candidatesFor(robin);

        assertThat(candidates).extracting(AdvanceService.Candidate::transactionId).containsExactly(second, first);
        assertThat(candidates.getFirst().amountCents()).isEqualTo(2000);
        assertThat(candidates.getFirst().booked()).isEqualTo(LocalDate.parse("2026-11-15"));
        assertThat(candidates).extracting(AdvanceService.Candidate::transactionId)
                .doesNotContain(early, outgoing, own, businessIn, linked, split, withIncomeLink);
        assertThat(savings).isNotNull();
    }

    @Test
    void aRowThatBecomesATransferOrIsNoLongerReportedIsNoCandidate() {
        long dinner = dinner("2026-11-10");
        long transfer = payback("2026-11-12", 3000);
        long gone = payback("2026-11-13", 3000);
        long fine = payback("2026-11-14", 3000);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        jdbc.sql("update transactions set no_longer_reported_at = '2026-11-20T10:00:00Z' where id = ?").param(gone).update();

        assertThat(advances.candidatesFor(advanceOf(dinner, 1))).extracting(AdvanceService.Candidate::transactionId).containsExactly(fine);
    }

    @Test
    void aClosedOrUnknownAdvanceHasNoCandidatesAndIsNotOpen() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long back = payback("2026-11-12", 3000);
        payback("2026-11-13", 3000);
        advances.link(back, entries(robin, "30.00"));

        assertThat(advances.openAdvance(robin)).isEmpty();
        assertThat(advances.candidatesFor(robin)).isEmpty();
        assertThat(advances.openAdvance(987654)).isEmpty();
        assertThat(advances.candidatesFor(987654)).isEmpty();
        assertThat(advances.openAdvance(advanceOf(dinner, 2))).isPresent();
    }

    // ----- writing off (issue #517)

    private long shopping() {
        return categories.categories().stream().filter(c -> c.name().equals("Shopping")).findFirst().orElseThrow().id();
    }

    private long spentIn(String month, long category) {
        return spending.spent(YearMonth.parse(month)).getOrDefault(category, 0L);
    }

    @Test
    void aWrittenOffAdvanceIsOwedNoMoreAndItsOpenRestCountsAsSpendingInTheBookingMonthOfTheAdvance() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);

        advances.writeOff(robin, shopping());

        assertThat(advances.open()).extracting(Advance::person).containsExactly("Alex Sample");
        assertThat(advances.totalOwedCents()).isEqualTo(3000);
        assertThat(advances.repaid()).as("written off is not paid back").isEmpty();
        assertThat(advances.writtenOff()).hasSize(1);
        Advance.WriteOff off = advances.writtenOff().getFirst().writeOff();
        assertThat(off.amountCents()).isEqualTo(3000);
        assertThat(off.categoryName()).isEqualTo("Shopping");
        assertThat(off.at()).isEqualTo(Instant.parse("2026-12-10T12:00:00Z"));
        assertThat(spentIn("2026-11", shopping())).as("the booking month of the advance, not the month it was written off").isEqualTo(3000);
        assertThat(spentIn("2026-12", shopping())).isZero();
        assertThat(spentIn("2026-11", eatingOut)).as("the split's own category part is unchanged").isEqualTo(3000);
        assertThat(AdvanceService.totalsPerPerson(advances.advances())).extracting(AdvanceService.PersonTotal::person).containsExactly("Alex Sample");
    }

    @Test
    void aPartlyRepaidAdvanceIsWrittenOffForWhatWasStillOpen() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        advances.link(payback("2026-11-12", 1200), entries(robin, "12.00"));

        advances.writeOff(robin, shopping());

        assertThat(advances.writtenOff().getFirst().writeOff().amountCents()).isEqualTo(1800);
        assertThat(advances.writtenOff().getFirst().openCents()).isEqualTo(1800);
        assertThat(spentIn("2026-11", shopping())).isEqualTo(1800);
        assertThat(advances.totalOwedCents()).as("only Alex Sample is still owing").isEqualTo(3000);
    }

    @Test
    void takingTheWriteOffBackMakesTheAdvanceOpenAgainAndTheSpendingGoes() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        advances.writeOff(robin, shopping());

        advances.undoWriteOff(robin);

        assertThat(advances.open()).extracting(Advance::person).containsExactly("Robin Example", "Alex Sample");
        assertThat(advances.writtenOff()).isEmpty();
        assertThat(advances.totalOwedCents()).isEqualTo(6000);
        assertThat(spentIn("2026-11", shopping())).isZero();
        advances.undoWriteOff(robin); // nothing to take back: nothing happens
        advances.writeOff(robin, shopping()); // and it can be written off again
        assertThat(advances.writtenOff()).hasSize(1);
    }

    @Test
    void aRepaymentCannotBeLinkedToAWrittenOffAdvanceUntilTheWriteOffIsTakenBack() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long back = payback("2026-11-12", 3000);
        advances.writeOff(robin, shopping());

        refused(Reason.WRITTEN_OFF, () -> advances.link(back, entries(robin, "30.00")));
        assertThat(settlements()).isZero();
        assertThat(advances.openFor(back)).extracting(Advance::person).containsExactly("Alex Sample");

        advances.undoWriteOff(robin);
        advances.link(back, entries(robin, "30.00"));
        assertThat(settlements()).isEqualTo(1);
    }

    @Test
    void onlyAnOpenAdvanceCanBeWrittenOffIntoAUsableCategory() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long other = advanceOf(dinner, 2);
        long archived = categories.add("Old things", null).id();
        categories.archive(archived);
        long business = categories.add("Business only", Scope.BUSINESS).id();
        long both = categories.add("Everything", null).id();
        long privateOnly = categories.add("Private only", Scope.PRIVATE).id();

        refused(Reason.CATEGORY_INVALID, () -> advances.writeOff(robin, archived));
        refused(Reason.CATEGORY_INVALID, () -> advances.writeOff(robin, business));
        refused(Reason.CATEGORY_INVALID, () -> advances.writeOff(robin, 987654));
        refused(Reason.UNKNOWN_ADVANCE, () -> advances.writeOff(987654, shopping()));
        assertThat(jdbc.sql("select count(*) from advance_write_off").query(Long.class).single()).isZero();

        advances.writeOff(robin, both);
        advances.writeOff(other, privateOnly);
        refused(Reason.UNKNOWN_ADVANCE, () -> advances.writeOff(robin, shopping())); // already written off
        assertThat(advances.writtenOff()).extracting(Advance::person).containsExactly("Robin Example", "Alex Sample");
    }

    @Test
    void aFullyRepaidAdvanceOrOneOfATransferCannotBeWrittenOffAndATransferStopsCountingAsSpending() {
        long dinner = dinner("2026-11-10");
        long robin = advanceOf(dinner, 1);
        long other = advanceOf(dinner, 2);
        advances.link(payback("2026-11-12", 3000), entries(robin, "30.00"));

        refused(Reason.UNKNOWN_ADVANCE, () -> advances.writeOff(robin, shopping()));

        advances.writeOff(other, shopping());
        assertThat(spentIn("2026-11", shopping())).isEqualTo(3000);
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(dinner).update();
        assertThat(spentIn("2026-11", shopping())).as("the advance's own row is a transfer now: it counts nowhere").isZero();
        assertThat(advances.writtenOff()).as("and it is not listed").isEmpty();
        jdbc.sql("update transactions set is_transfer = 0 where id = ?").param(dinner).update();
        assertThat(spentIn("2026-11", shopping())).as("nothing was deleted").isEqualTo(3000);
    }

    @Test
    void theSplitOfAWrittenOffAdvanceIsLockedUntilTheWriteOffIsTakenBackAndItsCategoryCannotBeDeleted() {
        long dinner = dinner("2026-11-10");
        long category = categories.add("Lost loans", null).id();
        advances.writeOff(advanceOf(dinner, 1), category);

        assertThatThrownBy(() -> categories.removeSplit(dinner)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.ADVANCE_WRITTEN_OFF));
        assertThatThrownBy(() -> categories.setSplit(dinner, List.of(new SplitParts.Row(String.valueOf(eatingOut), "30.00", ""), advanced("Robin Example", "60.00"))))
                .isInstanceOfSatisfying(CategoryException.class, e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.ADVANCE_WRITTEN_OFF));
        assertThat(categories.usage(category).bySplit()).as("a write-off stands on its category").isEqualTo(1);
        assertThatThrownBy(() -> categories.delete(category)).isInstanceOfSatisfying(CategoryException.class,
                e -> assertThat(e.reason()).isEqualTo(CategoryException.Reason.IN_USE));

        advances.undoWriteOff(advanceOf(dinner, 1));
        categories.removeSplit(dinner);
        categories.delete(category);
        assertThat(categories.split(dinner)).isEmpty();
    }

    @Test
    void writingOffLogsOnlyCounts() {
        long dinner = dinner("2026-11-10");
        LogCapture log = LogCapture.open();
        try (log) {
            advances.writeOff(advanceOf(dinner, 1), shopping());
            advances.undoWriteOff(advanceOf(dinner, 1));
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).contains("Wrote off an advance").contains("Took back a write-off")
                .doesNotContain("Robin Example", "Shopping", "3000", "30.00", "Corner Grocery");
    }

    // ----- totals per person (issue #520)

    @Test
    void theTotalsPerPersonAddUpTheOpenRestsLargestFirstAndAddUpToTheTotalOwed() {
        long first = dinner("2026-11-10"); // Robin Example 30.00, Alex Sample 30.00
        long second = deliver(everyday, "2026-11-12", -4000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(second, List.of(advanced(" robin example ", "25.00"), advanced("Alex Sample", "15.00")));
        long closed = deliver(everyday, "2026-11-14", -1000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(closed, List.of(advanced("Sam Friend", "6.00"), advanced("Sam Friend", "")));
        assertThat(closed).isPositive();
        long back = payback("2026-11-15", 600);
        advances.link(back, entries(advanceOf(closed, 1), "6.00"));
        long partly = payback("2026-11-16", 1000);
        advances.link(partly, entries(advanceOf(first, 2), "10.00"));

        List<AdvanceService.PersonTotal> totals = AdvanceService.totalsPerPerson(advances.advances());

        assertThat(totals).extracting(AdvanceService.PersonTotal::person).as("one person whatever the case, the oldest spelling, the largest first")
                .containsExactly("Robin Example", "Alex Sample", "Sam Friend");
        assertThat(totals).extracting(AdvanceService.PersonTotal::openCents).containsExactly(5500L, 3500L, 400L);
        assertThat(totals).extracting(AdvanceService.PersonTotal::advances).containsExactly(2, 2, 1);
        assertThat(totals.stream().mapToLong(AdvanceService.PersonTotal::openCents).sum()).isEqualTo(advances.totalOwedCents()).isEqualTo(9400);
        assertThat(AdvanceService.totalsPerPerson(List.of())).isEmpty();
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

    // ----- a repayment larger than what it pays back (issue #518)

    private List<finances.accounts.IncomeMonth.Received> otherIncome(String month) {
        return income.month(YearMonth.parse(month)).other();
    }

    @Test
    void theRestOfALargerRepaymentCountsAsIncomeAsItWouldWithoutTheLink() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 5000);
        assertThat(otherIncome("2026-11")).extracting(r -> r.amount().cents()).as("unlinked: all of it").containsExactly(5000L);

        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));

        assertThat(advances.leftOverCents(back)).isEqualTo(2000);
        assertThat(otherIncome("2026-11")).extracting(r -> r.amount().cents()).as("what was not linked").containsExactly(2000L);
        assertThat(otherIncome("2026-11")).extracting(finances.accounts.IncomeMonth.Received::transactionId).containsExactly(back);
        assertThat(income.countedAsIncome(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"))).contains(back);
        assertThat(advances.open()).extracting(Advance::person).containsExactly("Alex Sample");
    }

    @Test
    void aRepaymentThatIsLinkedInFullIsStillNoIncomeAndNothingIsLeftOver() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 3000);

        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));

        assertThat(otherIncome("2026-11")).isEmpty();
        assertThat(advances.leftOverCents(back)).isZero();
        assertThat(advances.leftOverCents(dinner)).as("a row that pays nothing back").isZero();
        assertThat(advances.leftOverCents(987654)).isZero();
    }

    @Test
    void theRestOfALargerRepaymentWithACategoryIsARefundOfThatCategoryForTheRestOnly() {
        long dinner = dinner("2026-11-10");
        long back = payback("2026-11-15", 5000);
        categories.setHand(back, shopping());
        assertThat(spentIn("2026-11", shopping())).as("income by rule 1 when it counts for no source: a categorised row is a refund").isEqualTo(-5000);

        advances.link(back, entries(advanceOf(dinner, 1), "30.00"));

        assertThat(spentIn("2026-11", shopping())).as("only the rest is a refund").isEqualTo(-2000);
        advances.link(back, entries(advanceOf(dinner, 1), "30.00", advanceOf(dinner, 2), "20.00"));
        assertThat(spentIn("2026-11", shopping())).as("nothing is left").isZero();
        advances.unlink(back);
        assertThat(spentIn("2026-11", shopping())).isEqualTo(-5000);
    }

    // ----- what is refused

    @Test
    void theAmountsCannotAddUpToMoreThanTheIncomingAmountButMayBeLess() {
        long dinner = dinner("2026-11-10");
        long back = deliver(everyday, "2026-11-15", 5000, "Robin Example", "NL80SHOP0000000102");

        assertThatThrownBy(() -> advances.link(back, entries(advanceOf(dinner, 1), "30.00", advanceOf(dinner, 2), "30.00")))
                .isInstanceOfSatisfying(AdvanceException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.SUM_OVER);
                    assertThat(e.count()).isEqualTo(1000);
                });
        assertThat(settlements()).isZero();

        advances.link(back, entries(advanceOf(dinner, 1), "25.00", advanceOf(dinner, 2), "20.00")); // 45.00 of 50.00: it was refused before #518
        assertThat(advances.linksOf(back)).extracting(AdvanceService.Link::amountCents).containsExactly(2500L, 2000L);
        assertThat(advances.leftOverCents(back)).isEqualTo(500);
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
}
