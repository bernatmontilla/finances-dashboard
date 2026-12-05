package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.FixedCostException.Reason;
import finances.accounts.FixedCostMonth.Status;
import finances.money.Money;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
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

/**
 * What the owner does by hand on a fixed cost's months (issues #68, #67 and #183): choosing the payment, ticking next month early and the
 * history of past months. A real, migrated SQLite file, no web layer. Fictional data only.
 */
class FixedCostByHandTest {

    private static final String ENERGY_IBAN = "NL10SHOP0000000101";

    private TestClock clock;
    private FixedCostService fixedCosts;
    private AccountService accounts;
    private TransactionService transactions;
    private JdbcClient jdbc;
    private Account everyday;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        clock = new TestClock(LocalDate.of(2026, 6, 12));
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
        fixedCosts = new FixedCostService(jdbc, clock, accounts, transactions);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private static LocalDate date(String day) {
        return LocalDate.parse(day);
    }

    /** 100.00 a month on the 15th, matched by IBAN; today is 12 June. */
    private FixedCost energy() {
        return fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-15"), "Example Energy",
                ENERGY_IBAN, null);
    }

    private long pay(Account account, String day, long cents, TransactionStatus status, String name, String iban, String reference) {
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(date(day), null, cents, "EUR", name, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long booked(String day, long cents, String reference) {
        return pay(everyday, day, cents, TransactionStatus.BOOKED, "Example Energy", ENERGY_IBAN, reference);
    }

    private FixedCostMonth month(FixedCost cost) {
        return fixedCosts.month(cost.id());
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(FixedCostException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private int chosenLinks() {
        return jdbc.sql("select count(*) from fixed_cost_match where chosen_by_hand = 1").query(Integer.class).single();
    }

    // ----- #68: choose the matched transaction by hand

    @Test
    void aPaymentTheMatchingRulesMissCanBeChosenAndMarksTheMonthPaid() {
        FixedCost cost = energy();
        long late = booked("2026-06-02", -5000, "REF-LATE"); // half the price, thirteen days early: neither rule fits
        fixedCosts.matchPayments();
        assertThat(month(cost).status()).as("the rules miss it, but a charge of the counterparty arrived in the window? not yet: 13 days")
                .isEqualTo(Status.STILL_TO_COME);

        fixedCosts.choosePayment(cost.id(), late);

        assertThat(month(cost).status()).isEqualTo(Status.PAID);
        assertThat(month(cost).payment()).get().extracting(Transaction::id).isEqualTo(late);
        assertThat(month(cost).byHand()).isFalse();
        assertThat(chosenLinks()).isEqualTo(1);
        assertThat(fixedCosts.links()).singleElement().satisfies(link -> assertThat(link.chosenByHand()).isTrue());
    }

    @Test
    void choosingAnotherPaymentChangesTheLinkAndFreesTheOldTransaction() {
        FixedCost cost = energy();
        long first = booked("2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        assertThat(fixedCosts.links()).singleElement().satisfies(link -> assertThat(link.chosenByHand()).isFalse());
        long second = booked("2026-06-03", -9000, "REF-2");

        fixedCosts.choosePayment(cost.id(), second);

        assertThat(month(cost).payment()).get().extracting(Transaction::id).isEqualTo(second);
        assertThat(jdbc.sql("select transaction_id from fixed_cost_match").query(Long.class).list()).containsExactly(second);
        // the first one is free: choosing it for another fixed cost works
        FixedCost other = fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-15"),
                null, null, null);
        fixedCosts.choosePayment(other.id(), first);
        assertThat(month(other).payment()).get().extracting(Transaction::id).isEqualTo(first);
    }

    @Test
    void choosingTheSameOneAgainIsFine() {
        FixedCost cost = energy();
        long payment = booked("2026-06-02", -5000, "REF-1");

        fixedCosts.choosePayment(cost.id(), payment);
        fixedCosts.choosePayment(cost.id(), payment);

        assertThat(fixedCosts.links()).hasSize(1);
    }

    @Test
    void matchingNeverMovesAChosenLinkAndDoesNotUseItsTransactionAgain() {
        FixedCost cost = energy();
        long chosen = booked("2026-06-02", -5000, "REF-CHOSEN");
        fixedCosts.choosePayment(cost.id(), chosen);
        booked("2026-06-15", -10000, "REF-BETTER");

        assertThat(fixedCosts.matchPayments()).as("the month has its link; nothing is added").isZero();

        assertThat(jdbc.sql("select transaction_id from fixed_cost_match").query(Long.class).list()).containsExactly(chosen);
    }

    @Test
    void aChangedCounterpartyOrAmountKeepsAChosenLinkThatMatchingWouldHaveDropped() {
        FixedCost cost = energy();
        long chosen = booked("2026-06-02", -5000, "REF-CHOSEN");
        fixedCosts.choosePayment(cost.id(), chosen);

        fixedCosts.update(cost.id(), "Example Energy", Scope.PRIVATE, Money.parse("120.00"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Gym", "NL80SHOP0000000102", null);

        assertThat(jdbc.sql("select transaction_id from fixed_cost_match").query(Long.class).list()).containsExactly(chosen);
        assertThat(chosenLinks()).isEqualTo(1);
    }

    @Test
    void aLinkMatchingMadeStillGoesWhenTheCounterpartyChanges() {
        FixedCost cost = energy();
        booked("2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).isEqualTo(1);

        fixedCosts.update(cost.id(), "Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Gym", "NL80SHOP0000000102", null);

        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).isZero();
    }

    @Test
    void anEarlierMonthsChosenLinkSurvivesATermsChangeThatDropsMatchedOnes() {
        FixedCost cost = energy();
        long may = booked("2026-05-15", -10000, "REF-MAY");
        fixedCosts.matchPayments();
        jdbc.sql("update fixed_cost_match set chosen_by_hand = 1 where transaction_id = ?").param(may).update();

        fixedCosts.update(cost.id(), "Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Gym", "NL80SHOP0000000102", null);

        assertThat(jdbc.sql("select transaction_id from fixed_cost_match").query(Long.class).list()).containsExactly(may);
    }

    @Test
    void theChoiceIsTheOwnersLastWordOverATickAnUntickAndASkip() {
        FixedCost cost = energy();
        long payment = booked("2026-06-02", -5000, "REF-1");
        fixedCosts.tick(cost.id());
        assertThat(month(cost).byHand()).isTrue();

        fixedCosts.choosePayment(cost.id(), payment);

        assertThat(month(cost).byHand()).as("the tick is gone, the payment shows").isFalse();
        assertThat(month(cost).payment()).isPresent();

        fixedCosts.untick(cost.id()); // nothing to untick by hand; the link is kept with an untick
        assertThat(month(cost).status()).isEqualTo(Status.STILL_TO_COME);
        fixedCosts.choosePayment(cost.id(), payment);
        assertThat(month(cost).status()).as("choosing again takes the untick away").isEqualTo(Status.PAID);

        fixedCosts.untick(cost.id());
        fixedCosts.skip(cost.id(), YearMonth.of(2026, 6));
        assertThat(month(cost).status()).isEqualTo(Status.SKIPPED);
        fixedCosts.choosePayment(cost.id(), payment);
        assertThat(month(cost).status()).isEqualTo(Status.PAID);
    }

    @Test
    void aPendingAnIncomingAnotherScopesAnUnknownAndATakenPaymentAreRefused() {
        FixedCost cost = energy();
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        long pending = pay(everyday, "2026-06-10", -5000, TransactionStatus.PENDING, "Example Energy", ENERGY_IBAN, "REF-PENDING");
        long incoming = booked("2026-06-10", 5000, "REF-IN");
        long other = pay(business, "2026-06-10", -5000, TransactionStatus.BOOKED, "Example Energy", ENERGY_IBAN, "REF-BIZ");

        refuse(Reason.TRANSACTION_NOT_A_PAYMENT, () -> fixedCosts.choosePayment(cost.id(), pending));
        refuse(Reason.TRANSACTION_NOT_A_PAYMENT, () -> fixedCosts.choosePayment(cost.id(), incoming));
        refuse(Reason.TRANSACTION_NOT_A_PAYMENT, () -> fixedCosts.choosePayment(cost.id(), other));
        refuse(Reason.TRANSACTION_NOT_FOUND, () -> fixedCosts.choosePayment(cost.id(), 99999));

        long taken = booked("2026-06-15", -10000, "REF-TAKEN");
        fixedCosts.matchPayments();
        FixedCost another = fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-15"),
                null, null, null);
        refuse(Reason.TRANSACTION_TAKEN, () -> fixedCosts.choosePayment(another.id(), taken));
        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aPausedAnEndedOrNotThisMonthFixedCostRefusesAChoice() {
        long payment = booked("2026-06-10", -5000, "REF-1");
        FixedCost paused = energy();
        fixedCosts.pause(paused.id());
        refuse(Reason.PAUSED, () -> fixedCosts.choosePayment(paused.id(), payment));
        FixedCost ended = fixedCosts.create("Ended", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        fixedCosts.end(ended.id(), date("2026-05-31"));
        refuse(Reason.ENDED, () -> fixedCosts.choosePayment(ended.id(), payment));
        FixedCost yearly = fixedCosts.create("Yearly", Scope.PRIVATE, Money.parse("120.00"), Rhythm.YEARLY, date("2026-03-10"), null, null, null);
        refuse(Reason.NO_CHARGE_THIS_MONTH, () -> fixedCosts.choosePayment(yearly.id(), payment));
        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).isZero();
    }

    @Test
    void thePickerListsTheCurrentOneFirstThenLikelyOnesThenTheRestAndMarksWhatIsTaken() {
        FixedCost cost = energy();
        long current = booked("2026-06-02", -5000, "REF-CURRENT");
        fixedCosts.choosePayment(cost.id(), current);
        long close = booked("2026-06-11", -10100, "REF-CLOSE");
        long counterparty = booked("2026-06-01", -2500, "REF-IBAN");
        long unrelated = pay(everyday, "2026-06-08", -777, TransactionStatus.BOOKED, "Corner Grocery", "NL53SHOP0000000103", "REF-GROCERY");
        FixedCost other = fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        fixedCosts.choosePayment(other.id(), unrelated);
        pay(everyday, "2026-06-09", 4000, TransactionStatus.BOOKED, "Example Client BV", "NL10SHOP0000000101", "REF-INCOMING");
        pay(everyday, "2026-06-09", -4000, TransactionStatus.PENDING, "Example Energy", ENERGY_IBAN, "REF-PENDING");

        List<PaymentChoice> choices = fixedCosts.paymentChoices(cost.id());

        assertThat(choices).extracting(c -> c.transaction().id()).as("incoming and pending rows are not offered")
                .containsExactly(current, close, counterparty, unrelated);
        assertThat(choices.get(0).current()).isTrue();
        assertThat(choices.get(1).likely()).isTrue();
        assertThat(choices.get(2).likely()).as("the counterparty's, at any amount").isTrue();
        assertThat(choices.get(3).likely()).isFalse();
        assertThat(choices.get(3).marksOther()).isTrue();
    }

    @Test
    void aPaymentOnAnArchivedAccountOfTheScopeCanBeChosen() {
        FixedCost cost = energy();
        Account old = accounts.addManual("Old everyday", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        long payment = pay(old, "2026-06-03", -4000, TransactionStatus.BOOKED, "Example Energy", ENERGY_IBAN, "REF-OLD");
        accounts.archive(old.id());

        assertThat(fixedCosts.paymentChoices(cost.id())).extracting(c -> c.transaction().id()).contains(payment);
        fixedCosts.choosePayment(cost.id(), payment);

        assertThat(month(cost).status()).isEqualTo(Status.PAID);
    }

    // ----- #67: tick next month's occurrence early

    @Test
    void nextMonthCanBeTickedEarlyAndStaysTickedWhenItBecomesThisMonth() {
        FixedCost cost = energy();
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id())).isEqualTo(
                new FixedCostNext(date("2026-07-15"), FixedCostNext.State.OPEN));

        fixedCosts.tickNext(cost.id());

        assertThat(month(cost).status()).as("this month is untouched").isEqualTo(Status.STILL_TO_COME);
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id()).state()).isEqualTo(FixedCostNext.State.TICKED);
        assertThat(fixedCosts.ticks()).extracting(FixedCostTick::month).containsExactly(YearMonth.of(2026, 7));
        clock.set(date("2026-07-01"));
        assertThat(month(cost).status()).isEqualTo(Status.PAID);
        assertThat(month(cost).byHand()).isTrue();
    }

    @Test
    void aChargeTickedEarlyIsNotStillToComeInTheForecastRange() {
        FixedCost cost = energy();
        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-12"), date("2026-07-31"))).extracting(m -> m.expected().orElseThrow())
                .containsExactly(date("2026-06-15"), date("2026-07-15"));

        fixedCosts.tickNext(cost.id());

        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-12"), date("2026-07-31"))).extracting(m -> m.expected().orElseThrow())
                .containsExactly(date("2026-06-15"));
    }

    @Test
    void unTickingNextMonthTakesTheTickAwayAndKeepsNothingWhenNothingWasMatched() {
        FixedCost cost = energy();
        fixedCosts.tickNext(cost.id());
        fixedCosts.untickNext(cost.id());

        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id()).state()).isEqualTo(FixedCostNext.State.OPEN);
        assertThat(fixedCosts.ticks()).isEmpty();
        assertThat(jdbc.sql("select count(*) from fixed_cost_unpaid").query(Integer.class).single()).isZero();
    }

    @Test
    void aMatchedNextMonthShowsAsMatchedAnUntickOfItIsKeptAndATickBeatsIt() {
        clock.set(date("2026-06-28"));
        FixedCost cost = fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-03"),
                "Example Energy", ENERGY_IBAN, null);
        booked("2026-06-27", -10000, "REF-EARLY"); // inside the window of the charge expected 3 July
        fixedCosts.matchPayments();
        assertThat(fixedCosts.links()).extracting(StoredFixedCostMatch::month).containsExactly(YearMonth.of(2026, 7));
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id()).state()).isEqualTo(FixedCostNext.State.MATCHED);

        fixedCosts.untickNext(cost.id());
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id()).state()).as("not paid after all, the link is kept").isEqualTo(FixedCostNext.State.OPEN);
        assertThat(fixedCosts.links()).hasSize(1);
        fixedCosts.matchPayments();
        assertThat(fixedCosts.links()).hasSize(1);

        fixedCosts.tickNext(cost.id());
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id()).state()).isEqualTo(FixedCostNext.State.TICKED);
        assertThat(jdbc.sql("select count(*) from fixed_cost_unpaid").query(Integer.class).single()).as("a tick is the last word").isZero();
    }

    @Test
    void tickingNextMonthIsRefusedWhenPausedEndedOrNotChargedNextMonth() {
        FixedCost paused = energy();
        fixedCosts.pause(paused.id());
        refuse(Reason.PAUSED, () -> fixedCosts.tickNext(paused.id()));
        FixedCost ended = fixedCosts.create("Ended", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        fixedCosts.end(ended.id(), date("2026-05-31"));
        refuse(Reason.ENDED, () -> fixedCosts.tickNext(ended.id()));
        FixedCost yearly = fixedCosts.create("Yearly", Scope.PRIVATE, Money.parse("120.00"), Rhythm.YEARLY, date("2026-03-10"), null, null, null);
        refuse(Reason.NO_CHARGE_NEXT_MONTH, () -> fixedCosts.tickNext(yearly.id()));
        refuse(Reason.NO_CHARGE_NEXT_MONTH, () -> fixedCosts.untickNext(yearly.id()));
        FixedCost endsThisMonth = fixedCosts.create("Ends soon", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        fixedCosts.end(endsThisMonth.id(), date("2026-06-30"));
        refuse(Reason.NO_CHARGE_NEXT_MONTH, () -> fixedCosts.tickNext(endsThisMonth.id()));

        assertThat(fixedCosts.ticks()).isEmpty();
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE)).as("only a running cost with a charge next month is listed").isEmpty();
    }

    @Test
    void aYearlyCostIsOfferedNextMonthOnlyInTheMonthBeforeItsCharge() {
        FixedCost yearly = fixedCosts.create("Yearly", Scope.PRIVATE, Money.parse("120.00"), Rhythm.YEARLY, date("2025-07-10"), null, null, null);

        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(yearly.id())).isEqualTo(new FixedCostNext(date("2026-07-10"), FixedCostNext.State.OPEN));
        fixedCosts.tickNext(yearly.id());
        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(yearly.id()).state()).isEqualTo(FixedCostNext.State.TICKED);
    }

    @Test
    void anEarlyTickSurvivesAnEditOfTheFixedCost() {
        FixedCost cost = energy();
        fixedCosts.tickNext(cost.id());

        fixedCosts.update(cost.id(), "Example Energy", Scope.PRIVATE, Money.parse("120.00"), Rhythm.MONTHLY, date("2026-01-20"), "Example Energy",
                ENERGY_IBAN, null);

        assertThat(fixedCosts.nextMonths(Scope.PRIVATE).get(cost.id())).isEqualTo(new FixedCostNext(date("2026-07-20"), FixedCostNext.State.TICKED));
    }

    // ----- #183: the history of past months

    private List<FixedCostHistoryEntry> history(FixedCost cost) {
        return fixedCosts.history(cost.scope()).getOrDefault(cost.id(), List.of());
    }

    private static List<FixedCostHistoryEntry.Kind> kinds(List<FixedCostHistoryEntry> entries) {
        return entries.stream().map(FixedCostHistoryEntry::kind).toList();
    }

    /** Entered on 10 January, so no month since is "before it was entered"; today is 12 June. */
    private FixedCost enteredInJanuary() {
        clock.set(date("2026-01-10"));
        FixedCost cost = energy();
        clock.set(date("2026-06-12"));
        return cost;
    }

    @Test
    void theHistoryListsPaidByMatchPaidByHandSkippedAndMissingMonthsNewestFirst() {
        FixedCost cost = enteredInJanuary();
        long february = booked("2026-02-16", -10000, "REF-FEB");
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-03', '2026-03-20T08:00:00Z')").param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, '2026-04', '2026-04-20T08:00:00Z')").param(cost.id()).update();
        fixedCosts.matchPayments();

        List<FixedCostHistoryEntry> entries = history(cost);

        assertThat(entries).extracting(FixedCostHistoryEntry::month).containsExactly(YearMonth.of(2026, 5), YearMonth.of(2026, 4),
                YearMonth.of(2026, 3), YearMonth.of(2026, 2), YearMonth.of(2026, 1));
        assertThat(kinds(entries)).containsExactly(FixedCostHistoryEntry.Kind.MISSING, FixedCostHistoryEntry.Kind.SKIPPED,
                FixedCostHistoryEntry.Kind.PAID_BY_HAND, FixedCostHistoryEntry.Kind.PAID_BY_MATCH, FixedCostHistoryEntry.Kind.MISSING);
        assertThat(entries.get(3).payment()).get().satisfies(payment -> {
            assertThat(payment.transactionId()).isEqualTo(february);
            assertThat(payment.booked()).isEqualTo(date("2026-02-16"));
            assertThat(payment.amount()).isEqualTo(Money.parse("100.00"));
        });
        assertThat(entries.get(0).expected()).isEqualTo(date("2026-05-15"));
    }

    @Test
    void aChargeThatArrivedAtAnotherPriceIsPaidAtThePriceItHad() {
        FixedCost cost = enteredInJanuary();
        long dearer = booked("2026-05-14", -13000, "REF-DEARER"); // beyond the tenth, so never linked; it arrived in the window all the same
        fixedCosts.matchPayments();
        assertThat(fixedCosts.links()).isEmpty();

        FixedCostHistoryEntry may = history(cost).getFirst();

        assertThat(may.kind()).isEqualTo(FixedCostHistoryEntry.Kind.PAID_BY_MATCH);
        assertThat(may.payment()).get().satisfies(payment -> {
            assertThat(payment.transactionId()).isEqualTo(dearer);
            assertThat(payment.amount()).isEqualTo(Money.parse("130.00"));
        });
        assertThat(fixedCosts.links()).as("reading the history stores nothing").isEmpty();
    }

    // ----- #242: the monthly review's view of one past month

    @Test
    void theReviewOfAMonthSaysWhatHappenedToEachFixedCostInThatMonthAndNotInTheOthers() {
        FixedCost cost = enteredInJanuary();
        clock.set(date("2026-01-10"));
        FixedCost gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.parse("20.00"), Rhythm.MONTHLY, date("2026-01-05"), "Example Gym",
                "NL80SHOP0000000102", null);
        clock.set(date("2026-06-12"));
        booked("2026-02-16", -10000, "REF-FEB");
        booked("2026-05-14", -13000, "REF-DEARER");
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-05', '2026-05-20T08:00:00Z')").param(gym.id()).update();
        fixedCosts.matchPayments();

        FixedCostReview february = fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 2));
        FixedCostReview may = fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 5));

        assertThat(february.covered()).isTrue();
        assertThat(february.paid()).extracting(line -> line.cost().id()).containsExactly(cost.id());
        assertThat(february.priceChanges()).as("100.00 paid, 100.00 stored").isEmpty();
        assertThat(february.missing()).extracting(line -> line.cost().id()).as("the gym had no charge booked").containsExactly(gym.id());
        assertThat(may.paid()).extracting(line -> line.cost().name()).containsExactly("Example Energy", "Example Gym");
        assertThat(may.priceChanges()).extracting(line -> line.cost().id()).as("130.00 paid, 100.00 stored").containsExactly(cost.id());
        assertThat(may.unmatched()).isEmpty();
    }

    @Test
    void onlyTheNewestPaidChargeIsComparedWithTodaysPriceAndATickedMonthHasNoAmount() {
        FixedCost cost = enteredInJanuary(); // 100.00 now
        booked("2026-03-16", -10000, "REF-MAR"); // paid at the price of its time
        booked("2026-05-14", -13000, "REF-MAY"); // the newest charge: 130.00 against 100.00
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-04', '2026-04-20T08:00:00Z')").param(cost.id()).update();
        fixedCosts.matchPayments();

        assertThat(fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 3)).priceChanges()).as("an older charge is never marked").isEmpty();
        assertThat(fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 5)).priceChanges()).hasSize(1);
        FixedCostReview april = fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 4));
        assertThat(april.paid()).singleElement().satisfies(line -> assertThat(line.entry().payment()).as("a tick records no amount").isEmpty());
        assertThat(april.priceChanges()).isEmpty();
    }

    @Test
    void aMonthThatIsNotOverOrTooFarBackIsNotCoveredAndAFixedCostWithoutCounterpartyIsNotMarked() {
        clock.set(date("2026-01-10"));
        FixedCost rent = fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.parse("800.00"), Rhythm.MONTHLY, date("2026-01-01"), null, null, null);
        clock.set(date("2026-06-12"));

        assertThat(fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 6)).covered()).as("this month is not over").isFalse();
        assertThat(fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2025, 5)).covered()).as("thirteen months back").isFalse();
        FixedCostReview may = fixedCosts.reviewOf(Scope.PRIVATE, YearMonth.of(2026, 5));
        assertThat(may.covered()).isTrue();
        assertThat(may.notMarked()).extracting(line -> line.cost().id()).containsExactly(rent.id());
        assertThat(may.unmatched()).as("nothing can be matched, so nothing is unmatched").isEmpty();
        assertThat(fixedCosts.reviewOf(Scope.BUSINESS, YearMonth.of(2026, 5)).lines()).as("another scope").isEmpty();
    }

    @Test
    void aMonthTheOwnerUntickedIsNotPaidEvenThoughATransactionIsLinked() {
        FixedCost cost = enteredInJanuary();
        booked("2026-05-15", -10000, "REF-MAY");
        fixedCosts.matchPayments();
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-05', '2026-05-20T08:00:00Z')").param(cost.id()).update();

        FixedCostHistoryEntry may = history(cost).getFirst();

        assertThat(may.kind()).isEqualTo(FixedCostHistoryEntry.Kind.MISSING);
        assertThat(may.payment()).isEmpty();
    }

    @Test
    void aFixedCostWithoutACounterpartyHasMonthsNotMarkedUnlessTheOwnerTickedThem() {
        clock.set(date("2026-01-10"));
        FixedCost cost = fixedCosts.create("By hand", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        clock.set(date("2026-06-12"));
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-04', '2026-04-20T08:00:00Z')").param(cost.id()).update();

        assertThat(kinds(history(cost))).containsExactly(FixedCostHistoryEntry.Kind.NOT_MARKED, FixedCostHistoryEntry.Kind.PAID_BY_HAND,
                FixedCostHistoryEntry.Kind.NOT_MARKED, FixedCostHistoryEntry.Kind.NOT_MARKED, FixedCostHistoryEntry.Kind.NOT_MARKED);
    }

    @Test
    void monthsBeforeTheFixedCostWasEnteredAreListedOnlyWhenSomethingIsKnownOfThem() {
        FixedCost cost = energy(); // entered on 12 June with a first charge on 15 January
        booked("2026-03-15", -10000, "REF-MAR");
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-02', '2026-06-12T08:00:00Z')").param(cost.id()).update();
        fixedCosts.matchPayments();

        assertThat(history(cost)).extracting(FixedCostHistoryEntry::month).containsExactly(YearMonth.of(2026, 3), YearMonth.of(2026, 2));
    }

    @Test
    void aMonthWhoseWindowIsStillOpenIsNotMissingYet() {
        clock.set(date("2026-01-10"));
        FixedCost cost = fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-28"), "Example Energy",
                ENERGY_IBAN, null);
        clock.set(date("2026-06-03"));

        List<FixedCostHistoryEntry> entries = history(cost);

        assertThat(entries.getFirst().month()).isEqualTo(YearMonth.of(2026, 5));
        assertThat(entries.getFirst().kind()).as("28 May plus seven days is 4 June").isEqualTo(FixedCostHistoryEntry.Kind.OPEN);
        assertThat(entries.get(1).kind()).isEqualTo(FixedCostHistoryEntry.Kind.MISSING);
    }

    @Test
    void aYearlyFixedCostListsOnlyItsChargeMonthsAndNoMonthBeforeItsFirstCharge() {
        clock.set(date("2024-01-10"));
        FixedCost yearly = fixedCosts.create("Yearly", Scope.PRIVATE, Money.parse("120.00"), Rhythm.YEARLY, date("2025-09-10"), "Example Insurance",
                null, null);
        clock.set(date("2026-06-12"));

        assertThat(history(yearly)).extracting(FixedCostHistoryEntry::month).containsExactly(YearMonth.of(2025, 9));
    }

    @Test
    void aPausedFixedCostHasNoMonthsAfterThePauseAndEachScopeHasItsOwnHistory() {
        FixedCost cost = enteredInJanuary();
        clock.set(date("2026-04-02"));
        fixedCosts.pause(cost.id());
        clock.set(date("2026-05-01"));
        FixedCost business = fixedCosts.create("Business cost", Scope.BUSINESS, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-05-01"), null, null,
                null);
        clock.set(date("2026-06-12"));

        assertThat(history(cost)).extracting(FixedCostHistoryEntry::month).as("up to the month it was paused").first()
                .isEqualTo(YearMonth.of(2026, 4));
        assertThat(fixedCosts.history(Scope.PRIVATE)).containsOnlyKeys(cost.id());
        assertThat(fixedCosts.history(Scope.BUSINESS)).containsOnlyKeys(business.id());
    }

    @Test
    void theHistoryGoesBackTwelveMonthsAtMost() {
        clock.set(date("2024-01-10"));
        FixedCost cost = fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2024-01-15"), "Example Energy",
                ENERGY_IBAN, null);
        clock.set(date("2026-06-12"));

        List<FixedCostHistoryEntry> entries = history(cost);

        assertThat(entries).hasSize(12);
        assertThat(entries.getFirst().month()).isEqualTo(YearMonth.of(2026, 5));
        assertThat(entries.getLast().month()).isEqualTo(YearMonth.of(2025, 6));
    }

    // ----- #387: a category for every uncategorised fixed cost in bulk

    private void categoryRows() {
        jdbc.sql("insert into category (id, name, scope, created_at) values (900, 'Test energy', 'private', '2026-01-01T10:00:00Z'), "
                + "(901, 'Test phone', 'private', '2026-01-01T10:00:00Z'), (902, 'Test office', 'business', '2026-01-01T10:00:00Z')").update();
    }

    /** A fixed cost whose matched payment was categorised by hand; the payment is booked on {@code day} with the given IBAN. */
    private FixedCost costWithCategorisedPayment(String name, String iban, String day, long category, String reference) {
        FixedCost cost = fixedCosts.create(name, Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null, iban, null);
        long payment = pay(everyday, day, -10000, TransactionStatus.BOOKED, name, iban, reference);
        fixedCosts.matchPayments();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-06-16T10:00:00Z')")
                .params(payment, category).update();
        return cost;
    }

    private Long storedCategory(FixedCost cost) {
        return jdbc.sql("select category_id from fixed_cost where id = ?").param(cost.id()).query(Long.class).optional().orElse(null);
    }

    @Test
    void everyUncategorisedFixedCostWithACategorisedMatchedPaymentIsProposedThatCategory() {
        categoryRows();
        FixedCost energy = costWithCategorisedPayment("Example Energy", ENERGY_IBAN, "2026-06-15", 900, "REF-E");
        FixedCost telecom = costWithCategorisedPayment("Example Telecom", "NL80SHOP0000000102", "2026-06-14", 901, "REF-T");
        FixedCost plain = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);

        assertThat(fixedCosts.categoryProposals()).extracting(p -> p.cost().id() + ":" + p.categoryId())
                .containsExactly(energy.id() + ":900", telecom.id() + ":901");
        assertThat(fixedCosts.categoryProposals()).as("nothing to propose for " + plain.name()).noneMatch(p -> p.cost().id() == plain.id());
        assertThat(storedCategory(energy)).as("a proposal stores nothing").isNull();
    }

    @Test
    void aFixedCostThatHasACategoryOrEndedOrWhoseOfferDoesNotFitIsNotProposed() {
        categoryRows();
        FixedCost has = costWithCategorisedPayment("Example Energy", ENERGY_IBAN, "2026-06-15", 900, "REF-E");
        jdbc.sql("update fixed_cost set category_id = 901 where id = ?").param(has.id()).update();
        FixedCost ended = costWithCategorisedPayment("Example Telecom", "NL80SHOP0000000102", "2026-06-14", 901, "REF-T");
        fixedCosts.end(ended.id(), date("2026-06-13"));
        clock.set(date("2026-06-14"));
        FixedCost wrongScope = costWithCategorisedPayment("Example Insurance", "NL53SHOP0000000103", "2026-06-14", 902, "REF-I");

        assertThat(wrongScope.id()).isPositive();
        assertThat(fixedCosts.categoryProposals()).isEmpty();
    }

    @Test
    void confirmingStoresTheCategoriesAndNothingElseChanges() {
        categoryRows();
        FixedCost energy = costWithCategorisedPayment("Example Energy", ENERGY_IBAN, "2026-06-15", 900, "REF-E");
        FixedCost telecom = costWithCategorisedPayment("Example Telecom", "NL80SHOP0000000102", "2026-06-14", 901, "REF-T");
        int links = fixedCosts.links().size();

        int stored = fixedCosts.acceptCategoryProposals(java.util.Map.of(energy.id(), 900L, telecom.id(), 901L));

        assertThat(stored).isEqualTo(2);
        assertThat(storedCategory(energy)).isEqualTo(900L);
        assertThat(storedCategory(telecom)).isEqualTo(901L);
        assertThat(fixedCosts.find(energy.id()).orElseThrow().changedAt()).isNotNull();
        assertThat(fixedCosts.links()).hasSize(links);
        assertThat(fixedCosts.categoryProposals()).isEmpty();
        assertThat(fixedCosts.acceptCategoryProposals(java.util.Map.of())).isZero();
    }

    @Test
    void aPickThatChangedSinceItWasShownRefusesTheWholeConfirmation() {
        categoryRows();
        FixedCost energy = costWithCategorisedPayment("Example Energy", ENERGY_IBAN, "2026-06-15", 900, "REF-E");
        FixedCost telecom = costWithCategorisedPayment("Example Telecom", "NL80SHOP0000000102", "2026-06-14", 901, "REF-T");
        // the owner gave telecom a category in the meantime
        jdbc.sql("update fixed_cost set category_id = 900 where id = ?").param(telecom.id()).update();

        refuse(Reason.CATEGORY_NOT_OFFERED, () -> fixedCosts.acceptCategoryProposals(java.util.Map.of(energy.id(), 900L, telecom.id(), 901L)));
        assertThat(storedCategory(energy)).as("nothing of the confirmation is stored").isNull();
        assertThat(storedCategory(telecom)).as("the owner's category is never replaced").isEqualTo(900L);
    }

    @Test
    void aCategoryThatIsNotTheOneOfferedOrAnUnknownFixedCostIsRefused() {
        categoryRows();
        FixedCost energy = costWithCategorisedPayment("Example Energy", ENERGY_IBAN, "2026-06-15", 900, "REF-E");

        refuse(Reason.CATEGORY_NOT_OFFERED, () -> fixedCosts.acceptCategoryProposals(java.util.Map.of(energy.id(), 901L)));
        refuse(Reason.CATEGORY_NOT_OFFERED, () -> fixedCosts.acceptCategoryProposals(java.util.Map.of(99999L, 900L)));
        assertThat(storedCategory(energy)).isNull();
    }

    /** A clock the test can move, one day at a time. */
    private static final class TestClock extends Clock {
        private volatile Instant now;

        TestClock(LocalDate day) {
            set(day);
        }

        void set(LocalDate day) {
            now = day.atTime(12, 0).toInstant(ZoneOffset.UTC);
        }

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
            return now;
        }
    }
}
