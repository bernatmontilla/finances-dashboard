package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.ReservationException.Reason;
import finances.money.Money;
import finances.money.Reserving;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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

/** The reservation rules on a real, migrated SQLite file, without the web layer. Fictional data only. */
class ReservationServiceTest {

    private static final LocalDate JAN_1 = LocalDate.of(2026, 1, 1);
    private static final LocalDate DEC_31 = LocalDate.of(2026, 12, 31);

    private TestClock clock;
    private ReservationService reservations;
    private AccountService accounts;
    private TransactionService transactions;
    private JdbcClient jdbc;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        clock = new TestClock(JAN_1);
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
        reservations = new ReservationService(jdbc, clock, accounts, transactions);
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private Reservation premium() {
        return reservations.create("Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31, false, null);
    }

    private Money reserved(Reservation reservation) {
        return reservations.standing(reservations.get(reservation.id())).reserved();
    }


    // ----- closing against a private expense of the bookkeeping tool (issue #173)

    @Test
    void aBookedPrivateExpenseIsACandidateOfAPrivateReservationAndLikelyWhenItFits() {
        Reservation rent = rentSeen(0);
        long energy = expense(DUE, 10000, "REF-K1");
        long grocery = spend(everyday(), DUE.minusDays(3), 4000, "REF-1");

        assertThat(reservations.paymentCandidates(rent.id())).extracting(c -> c.transaction().id(), PaymentCandidate::likely)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(energy, true), org.assertj.core.groups.Tuple.tuple(grocery, false));
        assertThat(reservations.paymentCandidates(rent.id()).getFirst().transaction().accountId())
                .isEqualTo(accounts.bookkeepingAccount().orElseThrow().id());
    }

    @Test
    void aRemovedExpenseARefundAndAnExpenseToAnOwnIbanAreNoCandidateAndABusinessReservationSeesNone() {
        Reservation rent = rentSeen(0);
        Reservation business = reservations.create("Business rent", Scope.BUSINESS, eur("100.00"), DUE, false, null);
        long wanted = expense(DUE, 10000, "REF-K1");
        removedByTheTool(expense(DUE, 10000, "REF-K2"));
        deliver(accounts.ensureBookkeepingAccount(), DUE, 10000, TransactionStatus.BOOKED, "REF-K3");
        long toOwn = expense(DUE, 10000, "REF-K4");
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(toOwn).update();

        assertThat(candidateIds(rent)).containsExactly(wanted);
        assertThat(candidateIds(business)).isEmpty();
    }

    @Test
    void aSearchFindsAPrivateExpenseButNotARemovedOneOrOneOfTheBusinessScope() {
        Reservation business = reservations.create("Business rent", Scope.BUSINESS, eur("100.00"), DUE, false, null);
        Reservation rent = rentSeen(5);
        long wanted = expense(DUE.minusDays(100), 5000, "REF-K1");
        removedByTheTool(expense(DUE.minusDays(100), 5001, "REF-K2"));

        assertThat(searched(rent, "insurance", null, null, 0)).containsExactly(wanted);
        assertThat(searched(business, "insurance", null, null, 0)).isEmpty();
    }

    @Test
    void aLikelyPrivateExpenseIsProposedLikeAnyOtherPayment() {
        Reservation insurance = insuranceSeenOnDec5();
        long expense = expense(LocalDate.of(2026, 12, 3), 24000, "REF-K1");

        assertThat(proposedFor(insurance)).isEqualTo(expense);
        assertThat(reservations.proposals(Scope.PRIVATE)).containsOnlyKeys(insurance.id());
    }

    @Test
    void aPrivateReservationClosedAgainstAnExpenseStoresTheLinkAndShowsThePaymentAndTheDifference() {
        Reservation created = reservations.create("Example Energy", Scope.PRIVATE, eur("100.00"), DEC_31, false, null);
        long paid = expense(JAN_1, 11234, "REF-K1");

        Reservation closed = reservations.close(created.id(), paid);

        assertThat(closed.isOpen()).isFalse();
        assertThat(link(created)).isEqualTo(paid);
        ClosedReservation row = closedRow(created);
        assertThat(row.payment().id()).isEqualTo(paid);
        assertThat(row.paid()).isEqualTo(eur("112.34"));
        assertThat(row.difference()).isEqualTo(eur("12.34"));
        assertThat(reservations.closedAgainst(paid)).extracting(Reservation::id).containsExactly(created.id());
        assertThat(reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.from(JAN_1)).closed()).extracting(c -> c.reservation().id())
                .containsExactly(created.id());
    }

    @Test
    void anExpenseThatIsRemovedARefundAndOneOfTheOtherScopeAreRefusedWithTheirOwnReasonAndNothingChanges() {
        Reservation created = premium();
        Reservation business = reservations.create("Business rent", Scope.BUSINESS, eur("100.00"), DEC_31, false, null);
        long removed = expense(JAN_1, 5000, "REF-K1");
        removedByTheTool(removed);
        long refund = deliver(accounts.ensureBookkeepingAccount(), JAN_1, 5000, TransactionStatus.BOOKED, "REF-K2");
        long fine = expense(JAN_1, 5000, "REF-K3");

        assertRefused(Reason.TRANSACTION_REMOVED, () -> reservations.close(created.id(), removed));
        assertRefused(Reason.TRANSACTION_NOT_SPENDING, () -> reservations.close(created.id(), refund));
        assertRefused(Reason.TRANSACTION_OUT_OF_SCOPE, () -> reservations.close(business.id(), fine));

        assertThat(reservations.get(created.id()).isOpen()).isTrue();
        assertThat(link(created)).isNull();
        assertThat(reservations.get(business.id()).isOpen()).isTrue();
        assertThat(link(business)).isNull();
    }

    @Test
    void aRowABankSyncNoLongerReportsIsRefusedToo() {
        Reservation created = premium();
        long gone = spend(everyday(), JAN_1, 5000, "REF-1");
        removedByTheTool(gone);

        assertRefused(Reason.TRANSACTION_REMOVED, () -> reservations.close(created.id(), gone));
        assertThat(reservations.get(created.id()).isOpen()).isTrue();
    }

    @Test
    void aYearlyReservationClosedAgainstAnExpenseStartsNextYearAtThePaidAmountWhenAsked() {
        Reservation created = yearlyPremium();
        long paid = expense(JAN_1, 123456, "REF-K1");

        reservations.close(created.id(), paid, true);

        assertThat(reservations.open(Scope.PRIVATE).getFirst().amount()).isEqualTo(eur("1234.56"));
    }

    @Test
    void theLinkToAnExpenseTheToolRemovesLaterStaysAndReopeningClearsIt() {
        Reservation created = premium();
        long paid = expense(JAN_1, 123456, "REF-K1");
        reservations.close(created.id(), paid);

        removedByTheTool(paid);

        assertThat(reservations.get(created.id()).isOpen()).isFalse();
        assertThat(link(created)).isEqualTo(paid);
        ClosedReservation row = closedRow(created);
        assertThat(row.paid()).isEqualTo(eur("1234.56"));
        assertThat(row.difference()).isEqualTo(eur("34.56"));
        assertThat(reservations.closedAgainst(paid)).extracting(Reservation::id).containsExactly(created.id());

        reservations.reopen(created.id());

        assertThat(link(created)).isNull();
    }

    @Test
    void theLinkCanBeChangedToAnExpenseAndBackButNotToARemovedOne() {
        Reservation created = premium();
        long bank = spend(everyday(), JAN_1, 120000, "REF-1");
        long paid = expense(JAN_1, 123456, "REF-K1");
        long removed = expense(JAN_1, 5000, "REF-K2");
        removedByTheTool(removed);
        closedAgainst(created, bank);

        reservations.changePayment(created.id(), paid);
        assertThat(link(created)).isEqualTo(paid);
        assertRefused(Reason.TRANSACTION_REMOVED, () -> reservations.changePayment(created.id(), removed));
        assertThat(link(created)).isEqualTo(paid);
        reservations.changePayment(created.id(), bank);

        assertThat(link(created)).isEqualTo(bank);
    }

    // ----- create

    @Test
    void allListsEveryReservationOpenAndClosedInIdOrder() {
        Reservation first = premium();
        Reservation second = reservations.create("Example Holiday", Scope.PRIVATE, eur("300.00"), DEC_31, false, null);
        reservations.close(first.id());

        assertThat(reservations.all()).extracting(Reservation::id).containsExactly(first.id(), second.id());
    }

    @Test
    void createsAReservationThatStartsAtZeroAndTrimsTheName() {
        Reservation created = reservations.create("  Example Insurance premium  ", Scope.PRIVATE, eur("1.200,00"), DEC_31, false, null);

        assertThat(created.name()).isEqualTo("Example Insurance premium");
        assertThat(created.amount()).isEqualTo(eur("1200.00"));
        assertThat(created.anchorDate()).isEqualTo(JAN_1);
        assertThat(created.anchorAmount()).isEqualTo(Money.zero());
        assertThat(created.isOpen()).isTrue();
        assertThat(created.isUntouched()).isTrue();
        ReservationStanding standing = reservations.standing(created);
        assertThat(standing.reserved()).isEqualTo(Money.zero());
        assertThat(standing.perMonth()).contains(eur("100.00"));
        assertThat(standing.overdue()).isFalse();
    }

    @Test
    void anAlreadyReservedAmountIsTheStart() {
        Reservation created = reservations.create("Holiday", Scope.PRIVATE, eur("1200.00"), DEC_31, false, eur("600.00"));
        assertThat(created.anchorAmount()).isEqualTo(eur("600.00"));
        assertThat(reserved(created)).isEqualTo(eur("600.00"));
    }

    @Test
    void createRefusesEachBadInputWithItsOwnReason() {
        assertRefused(Reason.NAME_REQUIRED, () -> reservations.create("   ", Scope.PRIVATE, eur("1.00"), DEC_31, false, null));
        assertRefused(Reason.NAME_REQUIRED, () -> reservations.create(null, Scope.PRIVATE, eur("1.00"), DEC_31, false, null));
        assertRefused(Reason.NAME_TOO_LONG, () -> reservations.create("x".repeat(101), Scope.PRIVATE, eur("1.00"), DEC_31, false, null));
        assertRefused(Reason.AMOUNT_NOT_POSITIVE, () -> reservations.create("A", Scope.PRIVATE, Money.zero(), DEC_31, false, null));
        assertRefused(Reason.AMOUNT_NOT_POSITIVE, () -> reservations.create("A", Scope.PRIVATE, eur("-5.00"), DEC_31, false, null));
        assertRefused(Reason.AMOUNT_TOO_LARGE, () -> reservations.create("A", Scope.PRIVATE, eur("100000000.01"), DEC_31, false, null));
        assertRefused(Reason.DUE_DATE_REQUIRED, () -> reservations.create("A", Scope.PRIVATE, eur("1.00"), null, false, null));
        assertRefused(Reason.DUE_DATE_IN_PAST, () -> reservations.create("A", Scope.PRIVATE, eur("1.00"), JAN_1.minusDays(1), false, null));
        assertRefused(Reason.DUE_DATE_TOO_FAR, () -> reservations.create("A", Scope.PRIVATE, eur("1.00"), JAN_1.plusYears(50).plusDays(1), false, null));
        assertRefused(Reason.INVALID_SCOPE, () -> reservations.create("A", null, eur("1.00"), DEC_31, false, null));
        assertRefused(Reason.RESERVED_OUT_OF_RANGE, () -> reservations.create("A", Scope.PRIVATE, eur("10.00"), DEC_31, false, eur("10.01")));
        assertRefused(Reason.RESERVED_OUT_OF_RANGE, () -> reservations.create("A", Scope.PRIVATE, eur("10.00"), DEC_31, false, eur("-1.00")));
        assertThat(reservations.open(Scope.PRIVATE)).isEmpty();
    }

    @Test
    void theLimitsThemselvesAreAccepted() {
        reservations.create("x".repeat(100), Scope.PRIVATE, eur("0.01"), JAN_1, false, null);
        reservations.create("Largest", Scope.BUSINESS, eur("100000000.00"), JAN_1.plusYears(50), false, null);
        assertThat(reservations.open(Scope.PRIVATE)).hasSize(1);
        assertThat(reservations.open(Scope.BUSINESS)).hasSize(1);
    }

    // ----- #243: what one past month did to the reservations

    @Test
    void theReviewOfAMonthSaysWhatEachOpenReservationBuiltUpWhereItIsKnownAndWhatWasClosedInIt() {
        Reservation premium = premium(); // 1 January, 1,200.00 due 31 December
        clock.set(LocalDate.of(2026, 3, 10));
        Reservation holiday = reservations.create("Example Holiday", Scope.PRIVATE, eur("300.00"), DEC_31, false, eur("30.00"));
        clock.set(LocalDate.of(2026, 4, 5));
        reservations.update(premium.id(), premium.name(), Scope.PRIVATE, eur("1500.00"), DEC_31, false); // moves the anchor to 5 April
        clock.set(LocalDate.of(2026, 4, 20));
        reservations.close(holiday.id());
        clock.set(LocalDate.of(2026, 6, 12));

        ReservationReview february = reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2026, 2));
        ReservationReview march = reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2026, 3));
        ReservationReview april = reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2026, 4));
        ReservationReview may = reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2026, 5));

        assertThat(february.openAtEnd()).as("the holiday did not exist yet; the premium's January schedule is gone after the edit")
                .singleElement().satisfies(line -> {
                    assertThat(line.reservation().id()).isEqualTo(premium.id());
                    assertThat(line.known()).isFalse();
                    assertThat(line.builtUp()).isNull();
                });
        assertThat(march.openAtEnd()).extracting(line -> line.reservation().id()).containsExactly(premium.id(), holiday.id());
        assertThat(march.openAtEnd().get(1)).satisfies(line -> {
            assertThat(line.known()).isTrue();
            assertThat(line.atStart()).isEqualTo(Money.zero());
            assertThat(line.atEnd().cents()).isGreaterThan(3_000L);
            assertThat(line.builtUp()).isEqualTo(line.atEnd());
        });
        assertThat(april.openAtEnd()).extracting(line -> line.reservation().id()).as("closed on 20 April").containsExactly(premium.id());
        assertThat(april.closed()).singleElement().satisfies(each -> {
            assertThat(each.reservation().id()).isEqualTo(holiday.id());
            assertThat(each.hasPayment()).isFalse();
        });
        assertThat(may.closed()).isEmpty();
        assertThat(may.openAtEnd()).singleElement().satisfies(line -> {
            assertThat(line.known()).isTrue();
            assertThat(line.builtUp().cents()).isPositive();
            assertThat(line.atEnd().cents() - line.atStart().cents()).isEqualTo(line.builtUp().cents());
            assertThat(line.overdue()).isFalse();
        });
        assertThat(reservations.reviewOf(Scope.BUSINESS, java.time.YearMonth.of(2026, 5)).isEmpty()).as("another scope").isTrue();
    }

    @Test
    void aReservationClosedAgainstAPaymentIsListedWithWhatWasPaidAgainstWhatWasReservedAndAnOverdueOneIsMarked() {
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        Reservation premium = reservations.create("Example Insurance premium", Scope.PRIVATE, eur("100.00"), LocalDate.of(2026, 2, 15), false, null);
        reservations.create("Example Gym", Scope.PRIVATE, eur("50.00"), LocalDate.of(2026, 2, 10), false, null);
        clock.set(LocalDate.of(2026, 2, 16));
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2026, 2, 15), null, -12000, "EUR",
                "Example Insurance", "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, "REF-1", "raw")));
        long payment = jdbc.sql("select id from transactions where reference = 'REF-1'").query(Long.class).single();
        reservations.close(premium.id(), payment);
        clock.set(LocalDate.of(2026, 6, 12));

        ReservationReview february = reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2026, 2));

        assertThat(february.closed()).singleElement().satisfies(each -> {
            assertThat(each.paid()).isEqualTo(eur("120.00"));
            assertThat(each.difference()).isEqualTo(eur("20.00"));
        });
        assertThat(february.openAtEnd()).singleElement().satisfies(line -> {
            assertThat(line.reservation().name()).isEqualTo("Example Gym");
            assertThat(line.overdue()).as("due on the 10th, still open at the end of the month").isTrue();
            assertThat(line.atEnd()).isEqualTo(eur("50.00"));
        });
        assertThat(reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2025, 12)).isEmpty()).as("before they existed").isTrue();
    }

    private static void assertRefused(Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ReservationException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    // ----- the build-up over time

    @Test
    void reservedSoFarGrowsEvenlyAndIsFullOnTheDueDate() {
        Reservation created = premium();
        clock.set(LocalDate.of(2026, 7, 2));
        assertThat(reserved(created)).isEqualTo(eur("600.00"));
        clock.set(DEC_31);
        assertThat(reserved(created)).isEqualTo(eur("1200.00"));
        assertThat(reservations.standing(created).perMonth()).isEmpty();
    }

    @Test
    void anOpenReservationPastItsDueDateStaysFullyReservedAndIsOverdue() {
        Reservation created = premium();
        clock.set(DEC_31.plusDays(1));
        ReservationStanding standing = reservations.standing(created);
        assertThat(standing.reserved()).isEqualTo(eur("1200.00"));
        assertThat(standing.overdue()).isTrue();
        assertThat(reservations.open(Scope.PRIVATE)).extracting(Reservation::id).containsExactly(created.id());
        clock.set(DEC_31.plusYears(3));
        assertThat(reservations.standing(created).reserved()).isEqualTo(eur("1200.00"));
        assertThat(reservations.standing(created).overdue()).isTrue();
    }

    // ----- change

    @Test
    void changingTheAmountHalfwayKeepsWhatWasReservedAndSpreadsTheRest() {
        Reservation created = premium();
        clock.set(LocalDate.of(2026, 7, 2)); // 600.00 reserved
        Reservation changed = reservations.update(created.id(), "Example Insurance premium", Scope.PRIVATE, eur("2400.00"), DEC_31, false);

        assertThat(changed.anchorDate()).isEqualTo(LocalDate.of(2026, 7, 2));
        assertThat(changed.anchorAmount()).isEqualTo(eur("600.00"));
        assertThat(changed.changedAt()).isNotNull();
        assertThat(reserved(changed)).isEqualTo(eur("600.00"));
        // 1,800.00 is left to build over the 182 days left: halfway through that, 600 + 900.
        clock.set(LocalDate.of(2026, 10, 1)); // 91 of 182 days
        assertThat(reserved(changed)).isEqualTo(eur("1500.00"));
        assertThat(reservations.standing(changed).perMonth()).isPresent();
    }

    @Test
    void loweringTheAmountBelowWhatIsReservedCapsItAtTheNewAmount() {
        Reservation created = premium();
        clock.set(LocalDate.of(2026, 7, 2)); // 600.00 reserved
        Reservation changed = reservations.update(created.id(), "Example Insurance premium", Scope.PRIVATE, eur("400.00"), DEC_31, false);
        assertThat(changed.anchorAmount()).isEqualTo(eur("400.00"));
        assertThat(reserved(changed)).isEqualTo(eur("400.00"));
        clock.set(DEC_31);
        assertThat(reserved(changed)).isEqualTo(eur("400.00"));
    }

    @Test
    void movingTheDueDateLaterLowersThePerMonthFigureAndLeavesWhatIsReservedAlone() {
        Reservation created = premium();
        clock.set(LocalDate.of(2026, 7, 2));
        Money before = reservations.standing(reservations.get(created.id())).perMonth().orElseThrow();
        Reservation changed = reservations.update(created.id(), "Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31.plusYears(1), false);

        assertThat(reserved(changed)).isEqualTo(eur("600.00"));
        Money after = reservations.standing(changed).perMonth().orElseThrow();
        assertThat(after.cents()).isLessThan(before.cents());
    }

    @Test
    void changingOnlyTheNameScopeOrYearlyFlagKeepsTheAnchor() {
        Reservation created = premium();
        clock.set(LocalDate.of(2026, 7, 2));
        Reservation changed = reservations.update(created.id(), "Renamed", Scope.BUSINESS, eur("1200.00"), DEC_31, true);
        assertThat(changed.anchorDate()).isEqualTo(JAN_1);
        assertThat(changed.anchorAmount()).isEqualTo(Money.zero());
        assertThat(changed.scope()).isEqualTo(Scope.BUSINESS);
        assertThat(changed.yearly()).isTrue();
        assertThat(changed.changedAt()).isNotNull();
        assertThat(reserved(changed)).isEqualTo(eur("600.00"));
    }

    @Test
    void anOverdueReservationCanBeRenamedWithoutMovingItsDueDate() {
        Reservation created = premium();
        clock.set(DEC_31.plusDays(10));
        Reservation changed = reservations.update(created.id(), "Renamed", Scope.PRIVATE, eur("1200.00"), DEC_31, false);
        assertThat(changed.name()).isEqualTo("Renamed");
        assertRefused(Reason.DUE_DATE_IN_PAST, () -> reservations.update(created.id(), "Renamed", Scope.PRIVATE, eur("1200.00"), DEC_31.minusDays(1), false));
    }

    @Test
    void setReservedByHandReAnchorsAndRefusesWhatIsOutOfRange() {
        Reservation created = premium();
        clock.set(LocalDate.of(2026, 7, 2));
        Reservation changed = reservations.setReserved(created.id(), eur("1000.00"));
        assertThat(changed.anchorDate()).isEqualTo(LocalDate.of(2026, 7, 2));
        assertThat(changed.anchorAmount()).isEqualTo(eur("1000.00"));
        assertThat(changed.changedAt()).isNotNull();
        assertThat(reserved(changed)).isEqualTo(eur("1000.00"));

        assertRefused(Reason.RESERVED_OUT_OF_RANGE, () -> reservations.setReserved(created.id(), eur("1200.01")));
        assertRefused(Reason.RESERVED_OUT_OF_RANGE, () -> reservations.setReserved(created.id(), eur("-0.01")));
        assertThat(reservations.setReserved(created.id(), Money.zero()).anchorAmount()).isEqualTo(Money.zero());
        // From the due date on setting it is refused (issue #51), so the full amount is checked on the day itself, after the rest.
        clock.set(DEC_31);
        assertThat(reserved(created)).isEqualTo(eur("1200.00"));
    }

    @Test
    void aClosedReservationCannotBeEdited() {
        Reservation created = premium();
        reservations.close(created.id());
        assertRefused(Reason.CLOSED, () -> reservations.update(created.id(), "A", Scope.PRIVATE, eur("1.00"), DEC_31, false));
        assertRefused(Reason.CLOSED, () -> reservations.setReserved(created.id(), eur("1.00")));
    }

    // ----- close, reopen, remove

    @Test
    void closingAYearlyReservationStartsNextYearsRound() {
        Reservation created = reservations.create("Example Insurance premium", Scope.BUSINESS, eur("1200.00"), DEC_31, true, null);
        clock.set(LocalDate.of(2026, 12, 20));
        reservations.close(created.id());

        assertThat(reservations.get(created.id()).isOpen()).isFalse();
        List<Reservation> open = reservations.open(Scope.BUSINESS);
        assertThat(open).singleElement().satisfies(next -> {
            assertThat(next.name()).isEqualTo("Example Insurance premium");
            assertThat(next.amount()).isEqualTo(eur("1200.00"));
            assertThat(next.scope()).isEqualTo(Scope.BUSINESS);
            assertThat(next.yearly()).isTrue();
            assertThat(next.dueDate()).isEqualTo(DEC_31.plusYears(1));
            assertThat(next.anchorDate()).isEqualTo(LocalDate.of(2026, 12, 20));
            assertThat(next.anchorAmount()).isEqualTo(Money.zero());
            assertThat(next.followsId()).isEqualTo(created.id());
            assertThat(next.changedAt()).isNull();
            assertThat(reserved(next)).isEqualTo(Money.zero());
        });
        assertThat(reservations.closed(Scope.BUSINESS)).extracting(Reservation::id).containsExactly(created.id());
    }

    @Test
    void aYearlyReservationDueOnTheTwentyNinthOfFebruaryContinuesOnTheTwentyEighth() {
        Reservation created = reservations.create("Leap", Scope.PRIVATE, eur("10.00"), LocalDate.of(2028, 2, 29), true, null);
        reservations.close(created.id());
        assertThat(reservations.open(Scope.PRIVATE)).singleElement().satisfies(next -> assertThat(next.dueDate()).isEqualTo(LocalDate.of(2029, 2, 28)));
    }

    private Reservation closeAndNext(Reservation round) {
        clock.set(round.dueDate());
        reservations.close(round.id());
        return reservations.open(Scope.PRIVATE).getFirst();
    }

    @Test
    void aReservationDueOnTheTwentyNinthOfFebruaryIsDueThatDayAgainInTheNextLeapYear() {
        Reservation round = reservations.create("Leap", Scope.PRIVATE, eur("10.00"), LocalDate.of(2028, 2, 29), true, null);
        List<LocalDate> due = new java.util.ArrayList<>();
        for (int year = 0; year < 8; year++) {
            round = closeAndNext(round);
            due.add(round.dueDate());
        }
        assertThat(due).containsExactly(LocalDate.of(2029, 2, 28), LocalDate.of(2030, 2, 28), LocalDate.of(2031, 2, 28), LocalDate.of(2032, 2, 29),
                LocalDate.of(2033, 2, 28), LocalDate.of(2034, 2, 28), LocalDate.of(2035, 2, 28), LocalDate.of(2036, 2, 29));
    }

    @Test
    void aReservationTheOwnerPutOnTheTwentyEighthOfFebruaryStaysThere() {
        Reservation typed = reservations.create("Typed", Scope.PRIVATE, eur("10.00"), LocalDate.of(2027, 2, 28), true, null);
        Reservation next = closeAndNext(typed);
        assertThat(next.dueDate()).isEqualTo(LocalDate.of(2028, 2, 28));

        // Moved from the 29th by the owner: that is the date from then on.
        Reservation leap = reservations.update(next.id(), "Typed", Scope.PRIVATE, eur("10.00"), LocalDate.of(2028, 2, 29), true);
        leap = reservations.update(leap.id(), "Typed", Scope.PRIVATE, eur("10.00"), LocalDate.of(2028, 2, 28), true);
        for (int year = 0; year < 4; year++) {
            leap = closeAndNext(leap);
        }
        assertThat(leap.dueDate()).isEqualTo(LocalDate.of(2032, 2, 28));
    }

    @Test
    void aLeapYearsRoundMovedFromTheTwentyNinthToTheTwentyEighthDecidesTheRoundsAfterIt() {
        Reservation round = reservations.create("Leap", Scope.PRIVATE, eur("10.00"), LocalDate.of(2028, 2, 29), true, null);
        for (int year = 0; year < 4; year++) {
            round = closeAndNext(round);
        }
        round = reservations.update(round.id(), "Leap", Scope.PRIVATE, eur("10.00"), LocalDate.of(2032, 2, 28), true);
        for (int year = 0; year < 4; year++) {
            round = closeAndNext(round);
        }
        assertThat(round.dueDate()).isEqualTo(LocalDate.of(2036, 2, 28));
    }

    @Test
    void closingAOneOffStartsNothing() {
        Reservation created = premium();
        reservations.close(created.id());
        assertThat(reservations.open(Scope.PRIVATE)).isEmpty();
        assertThat(reservations.closed(Scope.PRIVATE)).hasSize(1);
        assertRefused(Reason.ALREADY_CLOSED, () -> reservations.close(created.id()));
    }

    @Test
    void reopeningRemovesAnUntouchedNextRound() {
        Reservation created = reservations.create("Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31, true, null);
        reservations.close(created.id());
        Reservation reopened = reservations.reopen(created.id());

        assertThat(reopened.isOpen()).isTrue();
        assertThat(reservations.open(Scope.PRIVATE)).extracting(Reservation::id).containsExactly(created.id());
        assertThat(count("select count(*) from reservation")).isEqualTo(1);
        // And closing again starts a fresh round.
        reservations.close(created.id());
        assertThat(reservations.open(Scope.PRIVATE)).hasSize(1);
    }

    @Test
    void reopeningIsRefusedAndChangesNothingWhenTheNextRoundWasEditedOrClosed() {
        Reservation created = reservations.create("Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31, true, null);
        reservations.close(created.id());
        Reservation next = reservations.open(Scope.PRIVATE).getFirst();

        reservations.setReserved(next.id(), eur("10.00"));
        assertRefused(Reason.NEXT_ROUND_CHANGED, () -> reservations.reopen(created.id()));
        assertThat(reservations.get(created.id()).isOpen()).isFalse();
        assertThat(reservations.get(next.id()).anchorAmount()).isEqualTo(eur("10.00"));

        Reservation other = reservations.create("Second", Scope.PRIVATE, eur("100.00"), DEC_31, true, null);
        reservations.close(other.id());
        Reservation otherNext = reservations.open(Scope.PRIVATE).stream().filter(r -> r.followsId() != null && r.followsId() == other.id()).findFirst().orElseThrow();
        reservations.close(otherNext.id()); // a closed next round, which itself starts a round
        assertRefused(Reason.NEXT_ROUND_CHANGED, () -> reservations.reopen(other.id()));
        assertThat(reservations.get(other.id()).isOpen()).isFalse();
    }

    @Test
    void reopeningAnOpenReservationIsRefused() {
        Reservation created = premium();
        assertRefused(Reason.NOT_CLOSED, () -> reservations.reopen(created.id()));
    }

    @Test
    void removingAClosedReservationIsRefusedSoItsRoundsAndHistoryStay() {
        Reservation created = reservations.create("Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31, true, null);
        reservations.close(created.id());
        Reservation next = reservations.open(Scope.PRIVATE).getFirst();

        assertRefused(Reason.CLOSED, () -> reservations.remove(created.id()));

        assertThat(reservations.find(created.id())).isPresent();
        assertThat(reservations.get(next.id()).followsId()).isEqualTo(created.id());
    }

    @Test
    void anOpenReservationCanBeRemoved() {
        Reservation created = premium();

        reservations.remove(created.id());

        assertThat(reservations.find(created.id())).isEmpty();
        assertRefused(Reason.NOT_FOUND, () -> reservations.remove(created.id()));
    }

    @Test
    void aMissingReservationIsNotFound() {
        assertRefused(Reason.NOT_FOUND, () -> reservations.get(42));
        assertRefused(Reason.NOT_FOUND, () -> reservations.close(42));
    }

    // ----- setting what is reserved by hand

    @Test
    void settingWhatIsReservedIsRefusedOnTheDueDayAndWhenOverdueAndStillWorksTheDayBefore() {
        Reservation created = reservations.create("Holiday", Scope.PRIVATE, eur("1200.00"), JAN_1.plusDays(30), false, null);

        clock.set(JAN_1.plusDays(29));
        reservations.setReserved(created.id(), eur("300.00"));
        assertThat(reservations.get(created.id()).anchorAmount()).isEqualTo(eur("300.00"));

        clock.set(JAN_1.plusDays(30));
        assertRefused(Reason.DUE_NOT_SETTABLE, () -> reservations.setReserved(created.id(), eur("400.00")));
        clock.set(JAN_1.plusDays(45));
        assertRefused(Reason.DUE_NOT_SETTABLE, () -> reservations.setReserved(created.id(), eur("400.00")));

        assertThat(reservations.get(created.id()).anchorAmount()).isEqualTo(eur("300.00"));
        assertThat(reservations.get(created.id()).anchorDate()).isEqualTo(JAN_1.plusDays(29));
    }

    // ----- closing against a payment (issue #51)

    private Account everydayAccount;
    private Account businessAccount;

    /** The private current account, created on first use. */
    private Account everyday() {
        if (everydayAccount == null) {
            everydayAccount = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        }
        return everydayAccount;
    }

    private Account business() {
        if (businessAccount == null) {
            businessAccount = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        }
        return businessAccount;
    }

    private long deliver(Account account, LocalDate date, long cents, TransactionStatus status, String reference) {
        DeliveredTransaction delivered = new DeliveredTransaction(date, null, cents, "EUR", "Example Insurance", "NL10SHOP0000000101",
                "Premium", status, status == TransactionStatus.BOOKED ? reference : null, "raw:" + reference);
        transactions.deliver(account.id(), Source.CSV, List.of(delivered));
        return jdbc.sql("select max(id) from transactions where account_id = ?").param(account.id()).query(Long.class).single();
    }

    private long spend(Account account, LocalDate date, long cents, String reference) {
        return deliver(account, date, -cents, TransactionStatus.BOOKED, reference);
    }

    private Long link(Reservation reservation) {
        return reservations.get(reservation.id()).transactionId();
    }

    @Test
    void aReservationClosedAgainstABookedPaymentKeepsTheLink() {
        Reservation created = premium();
        long payment = spend(everyday(), JAN_1.minusDays(2), 123456, "REF-1");

        Reservation closed = reservations.close(created.id(), payment);

        assertThat(closed.isOpen()).isFalse();
        assertThat(closed.transactionId()).isEqualTo(payment);
        assertThat(link(created)).isEqualTo(payment);
    }

    @Test
    void closingWithoutATransactionLeavesTheLinkEmpty() {
        Reservation first = premium();
        Reservation second = reservations.create("Second", Scope.PRIVATE, eur("10.00"), DEC_31, false, null);

        assertThat(reservations.close(first.id()).transactionId()).isNull();
        assertThat(reservations.close(second.id(), null).transactionId()).isNull();
    }

    @Test
    void aPaymentThatCannotSettleItIsRefusedAndNothingChanges() {
        Reservation created = premium();
        Account everyday = everyday();
        long pending = deliver(everyday, JAN_1, -5000, TransactionStatus.PENDING, "REF-P");
        long income = deliver(everyday, JAN_1, 5000, TransactionStatus.BOOKED, "REF-I");
        long otherScope = spend(business(), JAN_1, 5000, "REF-B");

        assertRefused(Reason.TRANSACTION_NOT_BOOKED, () -> reservations.close(created.id(), pending));
        assertRefused(Reason.TRANSACTION_NOT_SPENDING, () -> reservations.close(created.id(), income));
        assertRefused(Reason.TRANSACTION_OUT_OF_SCOPE, () -> reservations.close(created.id(), otherScope));
        assertRefused(Reason.TRANSACTION_NOT_FOUND, () -> reservations.close(created.id(), 9999L));

        assertThat(reservations.get(created.id()).isOpen()).isTrue();
        assertThat(link(created)).isNull();
    }

    @Test
    void closingAClosedReservationAgainIsRefusedAndKeepsTheFirstLink() {
        Reservation created = premium();
        Account everyday = everyday();
        long first = spend(everyday, JAN_1, 100, "REF-1");
        long second = spend(everyday, JAN_1, 200, "REF-2");
        reservations.close(created.id(), first);

        assertRefused(Reason.ALREADY_CLOSED, () -> reservations.close(created.id(), second));

        assertThat(link(created)).isEqualTo(first);
        assertRefused(Reason.NOT_FOUND, () -> reservations.close(42, first));
    }

    @Test
    void aPaymentFromAnArchivedAccountOfTheScopeIsAccepted() {
        Reservation created = premium();
        Account everyday = everyday();
        long payment = spend(everyday, JAN_1, 100, "REF-1");
        accounts.archive(everyday.id());

        assertThat(reservations.close(created.id(), payment).transactionId()).isEqualTo(payment);
    }

    @Test
    void oneTransactionCanSettleTwoReservations() {
        Reservation one = premium();
        Reservation two = reservations.create("Second", Scope.PRIVATE, eur("10.00"), DEC_31, false, null);
        long payment = spend(everyday(), JAN_1, 1210, "REF-1");

        reservations.close(one.id(), payment);
        reservations.close(two.id(), payment);

        assertThat(link(one)).isEqualTo(payment);
        assertThat(link(two)).isEqualTo(payment);
    }

    @Test
    void closingAYearlyReservationAgainstAPaymentStartsAnUnlinkedNextRound() {
        Reservation created = reservations.create("Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31, true, null);
        long payment = spend(everyday(), JAN_1, 120000, "REF-1");

        reservations.close(created.id(), payment);

        Reservation next = reservations.open(Scope.PRIVATE).getFirst();
        assertThat(next.followsId()).isEqualTo(created.id());
        assertThat(next.transactionId()).isNull();
        assertThat(link(created)).isEqualTo(payment);
    }

    // ----- changing or removing the payment of a closed reservation (issue #53)

    private Reservation closedAgainst(Reservation reservation, long payment) {
        return reservations.close(reservation.id(), payment);
    }

    private ClosedReservation closedRow(Reservation reservation) {
        return reservations.closedWithPayments(reservation.scope()).stream().filter(c -> c.reservation().id() == reservation.id())
                .findFirst().orElseThrow();
    }

    @Test
    void changingThePaymentMovesTheLinkAndTheListShowsTheNewPaymentAndDifference() {
        Reservation premium = premium();
        long old = spend(everyday(), JAN_1, 120000, "REF-1");
        long replacement = spend(everyday(), JAN_1.plusDays(1), 123456, "REF-2");
        closedAgainst(premium, old);

        Reservation changed = reservations.changePayment(premium.id(), replacement);

        assertThat(changed.transactionId()).isEqualTo(replacement);
        ClosedReservation row = closedRow(premium);
        assertThat(row.payment().id()).isEqualTo(replacement);
        assertThat(row.paid()).isEqualTo(eur("1234.56"));
        assertThat(row.difference()).isEqualTo(eur("34.56"));
        assertThat(reservations.closedAgainst(old)).isEmpty();
        assertThat(reservations.closedAgainst(replacement)).extracting(Reservation::id).containsExactly(premium.id());
    }

    @Test
    void removingTheLinkLeavesNoPaymentAndNoDifference() {
        Reservation premium = premium();
        closedAgainst(premium, spend(everyday(), JAN_1, 120000, "REF-1"));

        Reservation changed = reservations.changePayment(premium.id(), null);

        assertThat(changed.transactionId()).isNull();
        assertThat(changed.isOpen()).isFalse();
        ClosedReservation row = closedRow(premium);
        assertThat(row.hasPayment()).isFalse();
        assertThat(row.difference()).isNull();
    }

    @Test
    void aLinkCanBeAddedToAReservationClosedWithoutOne() {
        Reservation premium = premium();
        reservations.close(premium.id());
        long payment = spend(everyday(), JAN_1, 120000, "REF-1");

        assertThat(reservations.changePayment(premium.id(), payment).transactionId()).isEqualTo(payment);
    }

    @Test
    void changingThePaymentTouchesNothingElseAndTheReviewKeepsTheMonth() {
        Reservation premium = premium();
        long old = spend(everyday(), JAN_1, 120000, "REF-1");
        long replacement = spend(everyday(), JAN_1, 100000, "REF-2");
        closedAgainst(premium, old);
        Reservation before = reservations.get(premium.id());
        clock.set(LocalDate.of(2026, 3, 10));

        reservations.changePayment(premium.id(), replacement);
        reservations.changePayment(premium.id(), null);

        Reservation after = reservations.get(premium.id());
        assertThat(after).isEqualTo(new Reservation(before.id(), before.name(), before.scope(), before.amount(), before.dueDate(),
                before.yearly(), before.anchorDate(), before.anchorAmount(), before.followsId(), before.createdAt(), before.changedAt(),
                before.closedAt(), null));
        assertThat(reservations.reviewOf(Scope.PRIVATE, java.time.YearMonth.of(2026, 1)).closed()).extracting(c -> c.reservation().id())
                .containsExactly(premium.id());
    }

    @Test
    void aYearlyReservationWhoseNextRoundWasEditedCanStillHaveItsPaymentChangedAndTheRoundStaysAsItWas() {
        Reservation premium = yearlyPremium();
        long old = spend(everyday(), JAN_1, 120000, "REF-1");
        long replacement = spend(everyday(), JAN_1, 123456, "REF-2");
        closedAgainst(premium, old);
        Reservation next = reservations.open(Scope.PRIVATE).getFirst();
        clock.set(LocalDate.of(2026, 2, 1));
        reservations.update(next.id(), next.name(), Scope.PRIVATE, eur("1300.00"), next.dueDate(), true);
        Reservation editedNext = reservations.get(next.id());
        assertThat(editedNext.isUntouched()).isFalse();
        assertRefused(Reason.NEXT_ROUND_CHANGED, () -> reservations.reopen(premium.id()));

        reservations.changePayment(premium.id(), replacement);
        reservations.changePayment(premium.id(), null);

        assertThat(link(premium)).isNull();
        assertThat(reservations.get(next.id())).isEqualTo(editedNext);
        assertThat(reservations.get(next.id()).followsId()).isEqualTo(premium.id());
    }

    @Test
    void aNextRoundThatTookThePaidAmountKeepsItWhenThePaymentChanges() {
        Reservation premium = yearlyPremium();
        long old = spend(everyday(), JAN_1, 123456, "REF-1");
        long replacement = spend(everyday(), JAN_1, 100000, "REF-2");
        reservations.close(premium.id(), old, true);

        reservations.changePayment(premium.id(), replacement);

        Reservation next = reservations.open(Scope.PRIVATE).getFirst();
        assertThat(next.amount()).isEqualTo(eur("1234.56"));
        assertThat(next.isUntouched()).isTrue();
        assertThat(reservations.all()).hasSize(2);
    }

    @Test
    void anOpenReservationAndAnUnknownOneAreRefusedAndNothingChanges() {
        Reservation open = premium();
        long payment = spend(everyday(), JAN_1, 120000, "REF-1");

        assertRefused(Reason.NOT_CLOSED, () -> reservations.changePayment(open.id(), payment));
        assertRefused(Reason.NOT_CLOSED, () -> reservations.changePayment(open.id(), null));
        assertRefused(Reason.NOT_FOUND, () -> reservations.changePayment(4242, payment));
        assertRefused(Reason.NOT_FOUND, () -> reservations.changePayment(4242, null));

        assertThat(reservations.get(open.id()).isOpen()).isTrue();
        assertThat(link(open)).isNull();
    }

    @Test
    void aPaymentThatCannotSettleItIsRefusedWithItsOwnReasonAndTheOldLinkStays() {
        Reservation premium = premium();
        Account everyday = everyday();
        long old = spend(everyday, JAN_1, 120000, "REF-1");
        long pending = deliver(everyday, JAN_1, -5000, TransactionStatus.PENDING, "REF-P");
        long income = deliver(everyday, JAN_1, 5000, TransactionStatus.BOOKED, "REF-I");
        long otherScope = spend(business(), JAN_1, 5000, "REF-B");
        closedAgainst(premium, old);

        assertRefused(Reason.TRANSACTION_NOT_FOUND, () -> reservations.changePayment(premium.id(), 9999L));
        assertRefused(Reason.TRANSACTION_NOT_BOOKED, () -> reservations.changePayment(premium.id(), pending));
        assertRefused(Reason.TRANSACTION_NOT_SPENDING, () -> reservations.changePayment(premium.id(), income));
        assertRefused(Reason.TRANSACTION_OUT_OF_SCOPE, () -> reservations.changePayment(premium.id(), otherScope));

        assertThat(link(premium)).isEqualTo(old);
    }

    /** A booked private expense of the bookkeeping tool (issue #173), of the private scope. */
    private long expense(LocalDate date, long cents, String reference) {
        return spend(accounts.ensureBookkeepingAccount(), date, cents, reference);
    }

    private void removedByTheTool(long expense) {
        jdbc.sql("update transactions set no_longer_reported_at = '2026-12-01T00:00:00Z' where id = ?").param(expense).update();
    }

    @Test
    void aPaymentFromAnArchivedAccountOfTheScopeAndOneAnotherReservationLinksAreAccepted() {
        Reservation one = premium();
        Reservation two = reservations.create("Second", Scope.PRIVATE, eur("10.00"), DEC_31, false, null);
        Account everyday = everyday();
        long first = spend(everyday, JAN_1, 100, "REF-1");
        long second = spend(everyday, JAN_1, 200, "REF-2");
        reservations.close(one.id(), first);
        closedAgainst(two, second);
        accounts.archive(everyday.id());

        reservations.changePayment(two.id(), first);

        assertThat(link(one)).isEqualTo(first);
        assertThat(link(two)).isEqualTo(first);
        assertThat(reservations.closedAgainst(first)).hasSize(2);
    }

    @Test
    void theSamePaymentAgainAndRemovingAMissingLinkChangeNothing() {
        Reservation linked = premium();
        Reservation plain = reservations.create("Plain", Scope.PRIVATE, eur("10.00"), DEC_31, false, null);
        long payment = spend(everyday(), JAN_1, 120000, "REF-1");
        closedAgainst(linked, payment);
        reservations.close(plain.id());
        Reservation linkedBefore = reservations.get(linked.id());
        Reservation plainBefore = reservations.get(plain.id());

        assertThat(reservations.changePayment(linked.id(), payment)).isEqualTo(linkedBefore);
        assertThat(reservations.changePayment(plain.id(), null)).isEqualTo(plainBefore);

        assertThat(reservations.get(linked.id())).isEqualTo(linkedBefore);
        assertThat(reservations.get(plain.id())).isEqualTo(plainBefore);
    }

    // ----- the paid amount for the next round (issue #60)

    private Reservation yearlyPremium() {
        return reservations.create("Example Insurance premium", Scope.PRIVATE, eur("1200.00"), DEC_31, true, null);
    }

    @Test
    void theNextRoundTakesThePaidAmountWhenAsked() {
        Reservation created = yearlyPremium();
        long payment = spend(everyday(), JAN_1, 123456, "REF-1");

        reservations.close(created.id(), payment, true);

        Reservation next = reservations.open(Scope.PRIVATE).getFirst();
        assertThat(next.amount()).isEqualTo(eur("1234.56"));
        assertThat(next.dueDate()).isEqualTo(DEC_31.plusYears(1));
        assertThat(next.anchorDate()).isEqualTo(JAN_1);
        assertThat(next.anchorAmount()).isEqualTo(Money.zero());
        assertThat(next.followsId()).isEqualTo(created.id());
        assertThat(next.changedAt()).isNull();
        assertThat(next.isUntouched()).isTrue();
    }

    @Test
    void theNextRoundKeepsTheClosedAmountWhenNotAsked() {
        Reservation created = yearlyPremium();
        long payment = spend(everyday(), JAN_1, 123456, "REF-1");

        reservations.close(created.id(), payment, false);

        assertThat(reservations.open(Scope.PRIVATE).getFirst().amount()).isEqualTo(eur("1200.00"));
    }

    @Test
    void closingWithTwoArgumentsStillKeepsTheClosedAmount() {
        Reservation created = yearlyPremium();
        long payment = spend(everyday(), JAN_1, 123456, "REF-1");

        reservations.close(created.id(), payment);

        assertThat(reservations.open(Scope.PRIVATE).getFirst().amount()).isEqualTo(eur("1200.00"));
    }

    @Test
    void aPaymentOfExactlyOrLessThanReservedIsUsedAsIs() {
        Reservation exact = yearlyPremium();
        reservations.close(exact.id(), spend(everyday(), JAN_1, 120000, "REF-1"), true);
        assertThat(reservations.open(Scope.PRIVATE).getFirst().amount()).isEqualTo(eur("1200.00"));

        Reservation less = reservations.create("Other yearly", Scope.PRIVATE, eur("1200.00"), DEC_31, true, null);
        reservations.close(less.id(), spend(everyday(), JAN_1, 10000, "REF-2"), true);
        assertThat(reservations.open(Scope.PRIVATE)).extracting(r -> r.amount().cents()).contains(10000L);
    }

    @Test
    void thePaidAmountIsIgnoredWithoutAYearlyRoundOrWithoutAPayment() {
        Reservation once = premium();
        reservations.close(once.id(), spend(everyday(), JAN_1, 123456, "REF-1"), true);
        assertThat(reservations.open(Scope.PRIVATE)).isEmpty();

        Reservation yearly = yearlyPremium();
        reservations.close(yearly.id(), null, true);
        assertThat(reservations.open(Scope.PRIVATE).getFirst().amount()).isEqualTo(eur("1200.00"));
    }

    @Test
    void reopeningRemovesANextRoundThatTookThePaidAmount() {
        Reservation created = yearlyPremium();
        reservations.close(created.id(), spend(everyday(), JAN_1, 123456, "REF-1"), true);

        Reservation reopened = reservations.reopen(created.id());

        assertThat(reopened.isOpen()).isTrue();
        assertThat(reopened.transactionId()).isNull();
        assertThat(reservations.open(Scope.PRIVATE)).extracting(Reservation::id).containsExactly(created.id());
    }

    @Test
    void aPaidAmountAboveTheMaximumIsRefusedAndChangesNothing() {
        Reservation created = yearlyPremium();
        long huge = spend(everyday(), JAN_1, Reserving.MAX_AMOUNT_CENTS + 1, "REF-1");

        assertRefused(Reason.PAID_TOO_LARGE, () -> reservations.close(created.id(), huge, true));

        assertThat(reservations.get(created.id()).isOpen()).isTrue();
        assertThat(link(created)).isNull();
        assertThat(reservations.open(Scope.PRIVATE)).hasSize(1);
        assertThat(reservations.close(created.id(), huge, false).transactionId()).isEqualTo(huge);
    }

    @Test
    void aPaymentClosesAnotherOnlyWhileAnotherClosedReservationLinksIt() {
        Reservation one = premium();
        Reservation two = reservations.create("Second", Scope.PRIVATE, eur("10.00"), DEC_31, false, null);
        long payment = spend(everyday(), JAN_1, 1210, "REF-1");
        long unlinked = spend(everyday(), JAN_1, 500, "REF-2");
        assertThat(reservations.closesAnother(two.id(), payment)).isFalse();

        reservations.close(one.id(), payment);

        assertThat(reservations.closesAnother(two.id(), payment)).isTrue();
        assertThat(reservations.closesAnother(one.id(), payment)).as("its own link does not count").isFalse();
        assertThat(reservations.closesAnother(two.id(), unlinked)).isFalse();
        assertThat(reservations.paymentCandidates(two.id())).extracting(c -> c.transaction().id(), PaymentCandidate::alreadyCloses)
                .contains(org.assertj.core.api.Assertions.tuple(payment, true), org.assertj.core.api.Assertions.tuple(unlinked, false));

        reservations.reopen(one.id());
        assertThat(reservations.closesAnother(two.id(), payment)).isFalse();
    }

    @Test
    void reopeningClearsTheLinkAndClosingAgainWithoutAPaymentLeavesItEmpty() {
        Reservation created = premium();
        long payment = spend(everyday(), JAN_1, 120000, "REF-1");
        reservations.close(created.id(), payment);

        Reservation reopened = reservations.reopen(created.id());
        assertThat(reopened.isOpen()).isTrue();
        assertThat(reopened.transactionId()).isNull();

        assertThat(reservations.close(created.id()).transactionId()).isNull();
    }

    @Test
    void aRefusedReopeningKeepsTheLink() {
        Reservation created = reservations.create("Yearly", Scope.PRIVATE, eur("100.00"), DEC_31, true, null);
        long payment = spend(everyday(), JAN_1, 10000, "REF-1");
        reservations.close(created.id(), payment);
        Reservation next = reservations.open(Scope.PRIVATE).getFirst();
        reservations.update(next.id(), "Renamed", Scope.PRIVATE, eur("100.00"), next.dueDate(), true);

        assertRefused(Reason.NEXT_ROUND_CHANGED, () -> reservations.reopen(created.id()));

        assertThat(link(created)).isEqualTo(payment);
    }

    @Test
    void aBankSyncThatRemovesPendingRowsLeavesALinkedBookedRowAlone() {
        Account bank = accounts.addFromBank("Everyday bank", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        DeliveredTransaction booked = new DeliveredTransaction(JAN_1, null, -120000, "EUR", "Example Insurance", "NL10SHOP0000000101",
                "Premium", TransactionStatus.BOOKED, "REF-1", "raw:1");
        DeliveredTransaction pending = new DeliveredTransaction(JAN_1, null, -500, "EUR", "Corner Grocery", "NL80SHOP0000000102",
                "Groceries", TransactionStatus.PENDING, null, "raw:2");
        transactions.deliverFromBank(bank.id(), List.of(booked, pending), null);
        long payment = transactions.forAccount(bank.id(), 0).items().stream().filter(t -> !t.pending()).findFirst().orElseThrow().id();
        Reservation created = premium();
        reservations.close(created.id(), payment);

        var report = transactions.deliverFromBank(bank.id(), List.of(booked), null);

        assertThat(report.pendingRemoved()).isEqualTo(1);
        assertThat(transactions.get(payment).pending()).isFalse();
        assertThat(link(created)).isEqualTo(payment);
    }

    // ----- the payments to pick from

    private static final LocalDate DUE = LocalDate.of(2026, 3, 1);

    /** A reservation of 100.00 due on {@link #DUE}, seen {@code daysAfterDue} days after it fell due. */
    private Reservation rentSeen(int daysAfterDue) {
        Reservation created = reservations.create("Rent", Scope.PRIVATE, eur("100.00"), DUE, false, null);
        clock.set(DUE.plusDays(daysAfterDue));
        return created;
    }

    private List<Long> candidateIds(Reservation reservation) {
        return reservations.paymentCandidates(reservation.id()).stream().map(c -> c.transaction().id()).toList();
    }

    @Test
    void theCandidatesAreTheBookedSpendingOfTheScopeInsideTheWindow() {
        Reservation rent = rentSeen(5);
        Account everyday = everyday();
        long first = spend(everyday, DUE.minusDays(60), 5000, "REF-1");
        spend(everyday, DUE.minusDays(61), 5000, "REF-2"); // the day before the window
        long today = spend(everyday, DUE.plusDays(5), 5000, "REF-3");
        spend(everyday, DUE.plusDays(6), 5000, "REF-4"); // after today
        deliver(everyday, DUE, 5000, TransactionStatus.BOOKED, "REF-5"); // income
        deliver(everyday, DUE, -5000, TransactionStatus.PENDING, "REF-6"); // pending
        spend(business(), DUE, 5000, "REF-7"); // other scope

        assertThat(candidateIds(rent)).containsExactlyInAnyOrder(first, today);
    }

    @Test
    void theWindowStartsSixtyDaysBeforeTheDueDateOrBeforeTodayWhicheverIsEarlier() {
        Reservation rent = rentSeen(0);
        clock.set(DUE.minusDays(20)); // not due yet: the window starts before today
        long early = spend(everyday(), DUE.minusDays(80), 5000, "REF-1");
        spend(everyday(), DUE.minusDays(81), 5000, "REF-2");

        assertThat(candidateIds(rent)).containsExactly(early);
    }

    @Test
    void atMostOneHundredCandidatesAreOffered() {
        Reservation rent = rentSeen(0);
        Account everyday = everyday();
        for (int i = 0; i < 101; i++) {
            spend(everyday, DUE.minusDays(i % 30), 5000 + i, "REF-" + i);
        }

        assertThat(reservations.paymentCandidates(rent.id())).hasSize(100);
    }

    @Test
    void aCandidateIsLikelyWithinTenPercentAndFourteenDaysOfTheDueDate() {
        Reservation rent = rentSeen(20);
        Account everyday = everyday();
        long exact = spend(everyday, DUE.plusDays(14), 11000, "REF-1"); // 10 % more, 14 days after: still likely
        long cheaper = spend(everyday, DUE.minusDays(14), 9000, "REF-2"); // 10 % less, 14 days before
        long tooMuch = spend(everyday, DUE, 11001, "REF-3"); // one cent over
        long tooLess = spend(everyday, DUE, 8999, "REF-4");
        long tooLate = spend(everyday, DUE.plusDays(15), 10000, "REF-5");
        long tooEarly = spend(everyday, DUE.minusDays(15), 10000, "REF-6");

        List<PaymentCandidate> candidates = reservations.paymentCandidates(rent.id());

        assertThat(candidates).filteredOn(PaymentCandidate::likely).extracting(c -> c.transaction().id())
                .containsExactlyInAnyOrder(exact, cheaper);
        assertThat(candidates).filteredOn(c -> !c.likely()).extracting(c -> c.transaction().id())
                .containsExactlyInAnyOrder(tooMuch, tooLess, tooLate, tooEarly);
    }

    @Test
    void likelyCandidatesComeFirstClosestAmountFirstThenClosestDateThenOldestId() {
        Reservation rent = rentSeen(20);
        Account everyday = everyday();
        long unlikelyNewest = spend(everyday, DUE.plusDays(20), 10000, "REF-1");
        long off = spend(everyday, DUE, 10500, "REF-2");
        long exactLater = spend(everyday, DUE.plusDays(3), 10000, "REF-3");
        long exactOnTheDay = spend(everyday, DUE, 10000, "REF-4");
        long exactOnTheDayToo = spend(everyday, DUE, 10000, "REF-5");

        assertThat(candidateIds(rent)).containsExactly(exactOnTheDay, exactOnTheDayToo, exactLater, off, unlikelyNewest);
        assertThat(reservations.paymentCandidates(rent.id())).extracting(PaymentCandidate::likely)
                .containsExactly(true, true, true, true, false);
    }

    @Test
    void thePaymentOfAClosedReservationIsListedWithItsDifference() {
        Reservation premium = premium();
        long payment = spend(everyday(), JAN_1, 123456, "REF-1");
        reservations.close(premium.id(), payment);
        Reservation plain = reservations.create("Plain", Scope.PRIVATE, eur("10.00"), DEC_31, false, null);
        reservations.close(plain.id());

        List<ClosedReservation> closed = reservations.closedWithPayments(Scope.PRIVATE);

        ClosedReservation linked = closed.stream().filter(c -> c.reservation().id() == premium.id()).findFirst().orElseThrow();
        assertThat(linked.payment().id()).isEqualTo(payment);
        assertThat(linked.paid()).isEqualTo(eur("1234.56"));
        assertThat(linked.difference()).isEqualTo(eur("34.56"));
        ClosedReservation unlinked = closed.stream().filter(c -> c.reservation().id() == plain.id()).findFirst().orElseThrow();
        assertThat(unlinked.payment()).isNull();
        assertThat(unlinked.paid()).isNull();
        assertThat(unlinked.difference()).isNull();
    }

    @Test
    void aPaymentOfLessThanReservedGivesANegativeDifference() {
        Reservation premium = premium();
        reservations.close(premium.id(), spend(everyday(), JAN_1, 100000, "REF-1"));

        assertThat(reservations.closedWithPayments(Scope.PRIVATE).getFirst().difference()).isEqualTo(eur("-200.00"));
    }

    @Test
    void aLinkedRowTheBankLaterTurnedIntoMoneyReceivedShowsNoDifference() {
        Reservation premium = premium();
        long payment = spend(everyday(), JAN_1, 120000, "REF-1");
        reservations.close(premium.id(), payment);
        jdbc.sql("update transactions set amount_cents = 120000 where id = ?").param(payment).update();

        ClosedReservation closed = reservations.closedWithPayments(Scope.PRIVATE).getFirst();

        assertThat(closed.hasPayment()).isFalse();
        assertThat(closed.difference()).isNull();
    }

    @Test
    void anAmountTooLargeToCompareIsNeverLikelyAndDoesNotBreakThePicker() {
        Reservation rent = rentSeen(0);
        long huge = spend(everyday(), DUE, Long.MAX_VALUE / 2, "REF-1");

        assertThat(reservations.paymentCandidates(rent.id())).singleElement().satisfies(c -> {
            assertThat(c.transaction().id()).isEqualTo(huge);
            assertThat(c.likely()).isFalse();
        });
    }

    // ----- proposing the payment that closes a reservation (issue #55)

    private static final LocalDate TODAY_55 = LocalDate.of(2026, 12, 5);
    private static final LocalDate DUE_55 = LocalDate.of(2026, 12, 10);

    /** A private reservation of 240.00 due on 10 December, seen on 5 December. */
    private Reservation insuranceSeenOnDec5() {
        clock.set(TODAY_55);
        return reservations.create("Example Insurance yearly", Scope.PRIVATE, eur("240.00"), DUE_55, false, null);
    }

    private Long proposedFor(Reservation reservation) {
        return reservations.proposedTransaction(reservation.id()).map(Transaction::id).orElse(null);
    }

    private List<String> tableCounts() {
        List<String> tables = jdbc.sql("select name from sqlite_master where type = 'table' and name not like 'sqlite_%' order by name")
                .query(String.class).list();
        return tables.stream().map(name -> name + "=" + count("select count(*) from \"" + name + "\"")).toList();
    }

    @Test
    void aLikelyBookedPaymentIsProposedForAnOpenReservation() {
        Reservation insurance = insuranceSeenOnDec5();
        long paid = spend(everyday(), LocalDate.of(2026, 12, 3), 24000, "REF-1");

        assertThat(proposedFor(insurance)).isEqualTo(paid);
        assertThat(reservations.proposals(Scope.PRIVATE)).containsOnlyKeys(insurance.id());
        assertThat(reservations.proposals(Scope.PRIVATE).get(insurance.id()).id()).isEqualTo(paid);
        assertThat(reservations.proposals(Scope.BUSINESS)).isEmpty();
    }

    @Test
    void theProposalFollowsTheLikelyRuleAtTheAmountEdges() {
        Reservation insurance = insuranceSeenOnDec5();
        Account everyday = everyday();
        spend(everyday, LocalDate.of(2026, 12, 3), 26401, "REF-1");
        spend(everyday, LocalDate.of(2026, 12, 3), 21599, "REF-2");
        assertThat(proposedFor(insurance)).as("a cent over a tenth more or less").isNull();

        long upper = spend(everyday, LocalDate.of(2026, 12, 3), 26400, "REF-3");
        assertThat(proposedFor(insurance)).as("exactly a tenth more").isEqualTo(upper);
        jdbc.sql("delete from transactions where id = ?").param(upper).update();
        long lower = spend(everyday, LocalDate.of(2026, 12, 3), 21600, "REF-4");
        assertThat(proposedFor(insurance)).as("exactly a tenth less").isEqualTo(lower);
    }

    @Test
    void theProposalFollowsTheLikelyRuleAtTheDateEdges() {
        Reservation insurance = insuranceSeenOnDec5();
        Account everyday = everyday();
        spend(everyday, DUE_55.minusDays(15), 24000, "REF-1");
        assertThat(proposedFor(insurance)).as("fifteen days before the due date").isNull();

        long edge = spend(everyday, DUE_55.minusDays(14), 24000, "REF-2");
        assertThat(proposedFor(insurance)).as("fourteen days before the due date").isEqualTo(edge);
    }

    @Test
    void aRowThatCannotSettleItIsNeverProposed() {
        Reservation insurance = insuranceSeenOnDec5();
        Account everyday = everyday();
        LocalDate day = LocalDate.of(2026, 12, 3);
        deliver(everyday, day, -24000, TransactionStatus.PENDING, "REF-P");
        long transfer = spend(everyday, day, 24000, "REF-T");
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        spend(business(), day, 24000, "REF-B");
        long gone = spend(everyday, day, 24000, "REF-G");
        jdbc.sql("update transactions set no_longer_reported_at = '2026-12-01T00:00:00Z' where id = ?").param(gone).update();
        deliver(everyday, day, 24000, TransactionStatus.BOOKED, "REF-I");

        assertThat(proposedFor(insurance)).isNull();
        assertThat(reservations.proposals(Scope.PRIVATE)).isEmpty();
    }

    @Test
    void aRowThatClosesAnotherClosedReservationIsNotProposedButOneOfAReopenedReservationIs() {
        Reservation insurance = insuranceSeenOnDec5();
        Reservation other = reservations.create("Example Gym year", Scope.PRIVATE, eur("240.00"), DUE_55, false, null);
        long paid = spend(everyday(), LocalDate.of(2026, 12, 3), 24000, "REF-1");
        reservations.close(other.id(), paid);

        assertThat(proposedFor(insurance)).as("closed against another reservation").isNull();

        reservations.reopen(other.id());

        assertThat(proposedFor(insurance)).as("the other one is open again and has no link left").isEqualTo(paid);
    }

    @Test
    void twoLikelyRowsClosestAmountWinsThenClosestDateThenLowestId() {
        Reservation insurance = insuranceSeenOnDec5();
        Account everyday = everyday();
        spend(everyday, LocalDate.of(2026, 12, 3), 24500, "REF-1");
        long nearer = spend(everyday, LocalDate.of(2026, 12, 1), 24100, "REF-2");
        assertThat(proposedFor(insurance)).as("closest amount").isEqualTo(nearer);

        long sooner = spend(everyday, LocalDate.of(2026, 12, 4), 24100, "REF-3");
        assertThat(proposedFor(insurance)).as("same amount: closest date").isEqualTo(sooner);

        spend(everyday, LocalDate.of(2026, 12, 4), 24100, "REF-4");
        assertThat(proposedFor(insurance)).as("same amount and day: lowest id").isEqualTo(sooner);
    }

    @Test
    void theProposalSkipsATopRowThatAlreadyClosesAnotherAndTakesTheNextLikelyOne() {
        Reservation insurance = insuranceSeenOnDec5();
        Reservation other = reservations.create("Example Gym year", Scope.PRIVATE, eur("240.00"), DUE_55, false, null);
        Account everyday = everyday();
        long exact = spend(everyday, LocalDate.of(2026, 12, 3), 24000, "REF-1");
        long near = spend(everyday, LocalDate.of(2026, 12, 3), 24100, "REF-2");
        reservations.close(other.id(), exact);

        assertThat(proposedFor(insurance)).isEqualTo(near);
    }

    @Test
    void aClosedReservationAndTheNextRoundOfAYearlyOneHaveNoProposal() {
        clock.set(TODAY_55);
        Reservation yearly = reservations.create("Example Insurance yearly", Scope.PRIVATE, eur("240.00"), DUE_55, true, null);
        long paid = spend(everyday(), LocalDate.of(2026, 12, 3), 24000, "REF-1");
        assertThat(proposedFor(yearly)).isEqualTo(paid);

        reservations.close(yearly.id(), paid);

        assertThat(reservations.proposedTransaction(yearly.id())).as("closed").isEmpty();
        Reservation next = reservations.open(Scope.PRIVATE).getFirst();
        assertThat(reservations.proposedTransaction(next.id())).as("next year's round").isEmpty();
        assertThat(reservations.proposals(Scope.PRIVATE)).isEmpty();
        assertThat(reservations.proposedTransaction(4242)).as("unknown").isEmpty();
    }

    @Test
    void workingOutProposalsWritesNothing() {
        insuranceSeenOnDec5();
        spend(everyday(), LocalDate.of(2026, 12, 3), 24000, "REF-1");
        List<String> before = tableCounts();
        String reservationsBefore = reservations.all().toString();

        reservations.proposals(Scope.PRIVATE);
        reservations.proposals(Scope.BUSINESS);
        reservations.proposedTransaction(reservations.open(Scope.PRIVATE).getFirst().id());

        assertThat(tableCounts()).isEqualTo(before);
        assertThat(reservations.all().toString()).isEqualTo(reservationsBefore);
    }

    // ----- the summary

    @Test
    void theSummaryOfAScopeHoldsTheTotalAndTheNextOnesDue() {
        reservations.create("Late", Scope.PRIVATE, eur("100.00"), DEC_31, false, eur("10.00"));
        reservations.create("Soon", Scope.PRIVATE, eur("50.00"), JAN_1.plusDays(30), false, eur("5.00"));
        reservations.create("Business one", Scope.BUSINESS, eur("70.00"), DEC_31, false, eur("7.00"));

        ReservationSummary summary = reservations.summary(Scope.PRIVATE, 1);
        assertThat(summary.reserved()).isEqualTo(eur("15.00"));
        assertThat(summary.open()).isEqualTo(2);
        assertThat(summary.next()).extracting(s -> s.reservation().name()).containsExactly("Soon");
        assertThat(reservations.summary(Scope.BUSINESS, 3).reserved()).isEqualTo(eur("7.00"));
        assertThat(reservations.summary(Scope.BUSINESS, 3).hasOpen()).isTrue();
    }

    @Test
    void theLargestAmountDoesNotOverflowAnywhere() {
        Reservation created = reservations.create("Largest", Scope.PRIVATE, Money.eur(Reserving.MAX_AMOUNT_CENTS), JAN_1.plusYears(50), false, null);
        clock.set(JAN_1.plusYears(50).minusDays(1));
        assertThat(reservations.standing(created).reserved().cents()).isBetween(0L, Reserving.MAX_AMOUNT_CENTS);
        assertThat(reservations.summary(Scope.PRIVATE, 3).reserved().cents()).isPositive();
    }

    // ----- searching the payments beyond the window (issue #54)

    private List<Long> searched(Reservation reservation, String text, LocalDate from, LocalDate to, int page) {
        return reservations.searchPayments(reservation.id(), text, from, to, page).items().stream().map(c -> c.transaction().id()).toList();
    }

    @Test
    void aSearchFindsABookedPaymentOfTheScopeFarOlderThanTheWindow() {
        Reservation rent = rentSeen(5);
        long old = spend(everyday(), DUE.minusDays(200), 5000, "REF-1");

        assertThat(candidateIds(rent)).as("outside the window").doesNotContain(old);
        assertThat(searched(rent, "insurance", null, null, 0)).containsExactly(old);
    }

    @Test
    void aSearchLeavesOutPendingIncomeTransfersNoLongerReportedAndOtherScopeRows() {
        Reservation rent = rentSeen(5);
        Account everyday = everyday();
        long wanted = spend(everyday, DUE.minusDays(100), 5000, "REF-1");
        deliver(everyday, DUE, -5001, TransactionStatus.PENDING, "REF-2");
        deliver(everyday, DUE, 5002, TransactionStatus.BOOKED, "REF-3");
        long transfer = spend(everyday, DUE, 5003, "REF-4");
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(transfer).update();
        long gone = spend(everyday, DUE, 5005, "REF-6");
        jdbc.sql("update transactions set no_longer_reported_at = '2026-03-01T00:00:00Z' where id = ?").param(gone).update();
        spend(business(), DUE, 5006, "REF-7");

        assertThat(searched(rent, "insurance", null, null, 0)).containsExactly(wanted);
    }

    @Test
    void aSearchIncludesTheRowsOfAnArchivedAccountOfTheScope() {
        Reservation rent = rentSeen(5);
        Account everyday = everyday();
        long payment = spend(everyday, DUE.minusDays(100), 5000, "REF-1");
        accounts.archive(everyday.id());

        assertThat(searched(rent, "insurance", null, null, 0)).containsExactly(payment);
    }

    @Test
    void aSearchNeverListsARowBookedAfterTodayEvenWhenToIsLater() {
        Reservation rent = rentSeen(5);
        long today = spend(everyday(), DUE.plusDays(5), 5000, "REF-1");
        spend(everyday(), DUE.plusDays(6), 5000, "REF-2");

        assertThat(searched(rent, "insurance", null, DUE.plusDays(30), 0)).containsExactly(today);
        assertThat(searched(rent, "insurance", null, null, 0)).containsExactly(today);
    }

    @Test
    void aSearchByDatesAloneListsEveryBookedSpendingRowInRangeNewestFirstWithBothEdgeDaysIncluded() {
        Reservation rent = rentSeen(5);
        Account everyday = everyday();
        spend(everyday, DUE.minusDays(11), 5000, "REF-1"); // the day before the range
        long first = spend(everyday, DUE.minusDays(10), 5000, "REF-2");
        long middle = spend(everyday, DUE.minusDays(5), 5000, "REF-3");
        long last = spend(everyday, DUE.minusDays(2), 5000, "REF-4");
        long sameDay = spend(everyday, DUE.minusDays(2), 5000, "REF-5");
        spend(everyday, DUE.minusDays(1), 5000, "REF-6"); // the day after the range

        assertThat(searched(rent, null, DUE.minusDays(10), DUE.minusDays(2), 0)).containsExactly(sameDay, last, middle, first);
        assertThat(searched(rent, "  ", DUE.minusDays(10), DUE.minusDays(2), 0)).as("a blank phrase is no phrase").hasSize(4);
    }

    @Test
    void aSearchPagesFiftyAtATimeAndAPageBeyondTheEndIsEmpty() {
        Reservation rent = rentSeen(5);
        for (int i = 0; i < 51; i++) {
            spend(everyday(), DUE.minusDays(100).plusDays(i % 20), 5000 + i, "REF-" + i);
        }

        PaymentCandidatePage first = reservations.searchPayments(rent.id(), "insurance", null, null, 0);
        PaymentCandidatePage second = reservations.searchPayments(rent.id(), "insurance", null, null, 1);
        PaymentCandidatePage beyond = reservations.searchPayments(rent.id(), "insurance", null, null, 5);

        assertThat(first.items()).hasSize(50);
        assertThat(first.hasNext()).isTrue();
        assertThat(first.hasPrevious()).isFalse();
        assertThat(second.items()).hasSize(1);
        assertThat(second.hasNext()).isFalse();
        assertThat(second.hasPrevious()).isTrue();
        assertThat(beyond.items()).isEmpty();
        assertThat(reservations.searchPayments(rent.id(), "insurance", null, null, -1).page()).as("a negative page is page 0").isZero();
    }

    @Test
    void aSearchMatchesAsTheTransactionsPageDoesAccentsAndCaseIgnoredAPercentSignLiteralAndALongPhraseCut() {
        Reservation rent = rentSeen(5);
        long plain = spend(everyday(), DUE.minusDays(100), 5000, "REF-1");
        jdbc.sql("update transactions set counterparty_name = 'Caf\u00e9 Voorbeeld', clean_counterparty = null, description = '50% off' where id = ?")
                .param(plain).update();
        long other = spend(everyday(), DUE.minusDays(101), 5000, "REF-2");

        assertThat(searched(rent, "CAFE", null, null, 0)).containsExactly(plain);
        assertThat(searched(rent, "%", null, null, 0)).containsExactly(plain);
        assertThat(searched(rent, "insurance", null, null, 0)).contains(other);
        assertThat(searched(rent, "x".repeat(300), null, null, 0)).isEmpty();
    }

    @Test
    void aSearchedRowIsMarkedLikelyAndAlreadyClosingAnotherLikeThePickerDoes() {
        Reservation rent = rentSeen(20);
        long likely = spend(everyday(), DUE.plusDays(2), 10500, "REF-1");
        long other = spend(everyday(), DUE.minusDays(100), 10500, "REF-2");
        Reservation closedOne = reservations.create("Other", Scope.PRIVATE, eur("10.00"), DUE.plusDays(30), false, null);
        reservations.close(closedOne.id(), other);

        assertThat(reservations.searchPayments(rent.id(), "insurance", null, null, 0).items())
                .extracting(c -> c.transaction().id(), PaymentCandidate::likely, PaymentCandidate::alreadyCloses)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(likely, true, false), org.assertj.core.groups.Tuple.tuple(other, false, true));
    }

    @Test
    void searchingAnUnknownReservationIsRefused() {
        assertRefused(Reason.NOT_FOUND, () -> reservations.searchPayments(4242, "x", null, null, 0));
    }

    private int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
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
