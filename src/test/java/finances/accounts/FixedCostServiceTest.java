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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The fixed cost rules on a real, migrated SQLite file, without the web layer. Fictional data only. */
class FixedCostServiceTest {

    private TestClock clock;
    private FixedCostService fixedCosts;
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
        clock = new TestClock(LocalDate.of(2026, 6, 1));
        accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
        fixedCosts = new FixedCostService(jdbc, clock, accounts, transactions);
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private static LocalDate date(String day) {
        return LocalDate.parse(day);
    }

    private FixedCost add(String name, Scope scope, String amount, Rhythm rhythm, String firstDue) {
        return fixedCosts.create(name, scope, eur(amount), rhythm, date(firstDue), null, null, null);
    }

    private FixedCost rent() {
        return add("Example Landlord rent", Scope.PRIVATE, "1234.56", Rhythm.MONTHLY, "2026-01-15");
    }

    private Status status(FixedCost cost) {
        return fixedCosts.month(cost.id()).status();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(FixedCostException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    // ----- create and totals

    @Test
    void allListsEveryFixedCostRunningPausedAndEndedInIdOrder() {
        var running = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 6, 1), null, null, null);
        var paused = fixedCosts.create("Example Telecom", Scope.BUSINESS, Money.eur(1500), Rhythm.QUARTERLY, LocalDate.of(2026, 6, 1), null, null, null);
        fixedCosts.pause(paused.id());
        var ended = fixedCosts.create("Example Energy", Scope.PRIVATE, Money.eur(9000), Rhythm.YEARLY, LocalDate.of(2026, 6, 1), null, null, null);
        fixedCosts.end(ended.id(), LocalDate.of(2026, 6, 30));

        assertThat(fixedCosts.all()).extracting(FixedCost::id).containsExactly(running.id(), paused.id(), ended.id());
    }

    @Test
    void theStoredAnswersAreReadWholeByFixedCostThenMonthWithTheirMoments() {
        var gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 6, 1), null, null, null);
        var rent = fixedCosts.create("Example Landlord rent", Scope.PRIVATE, Money.eur(90000), Rhythm.MONTHLY, LocalDate.of(2026, 6, 1), null, null, null);
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2027-01', '2026-12-01T08:00:00Z')").param(gym.id()).update();
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-09', '2026-12-02T08:00:00Z')").param(gym.id()).update();
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-12', '2026-12-03T08:00:00Z')").param(rent.id()).update();
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-10', '2026-12-04T08:00:00Z')").param(gym.id()).update();
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, '2026-11', '2026-12-05T08:00:00Z')").param(gym.id()).update();

        assertThat(fixedCosts.ticks()).containsExactly(
                new FixedCostTick(gym.id(), java.time.YearMonth.of(2026, 9), java.time.Instant.parse("2026-12-02T08:00:00Z")),
                new FixedCostTick(gym.id(), java.time.YearMonth.of(2027, 1), java.time.Instant.parse("2026-12-01T08:00:00Z")),
                new FixedCostTick(rent.id(), java.time.YearMonth.of(2026, 12), java.time.Instant.parse("2026-12-03T08:00:00Z")));
        assertThat(fixedCosts.unticks()).containsExactly(
                new FixedCostTick(gym.id(), java.time.YearMonth.of(2026, 10), java.time.Instant.parse("2026-12-04T08:00:00Z")));
        assertThat(fixedCosts.skips()).containsExactly(
                new FixedCostTick(gym.id(), java.time.YearMonth.of(2026, 11), java.time.Instant.parse("2026-12-05T08:00:00Z")));
    }

    @Test
    void createsAFixedCostTrimsTheNameAndKeepsTheOptionalPartsEmpty() {
        FixedCost created = fixedCosts.create("  Example Telecom  ", Scope.PRIVATE, eur("12,34"), Rhythm.MONTHLY, date("2026-06-03"), " ", "", null);

        assertThat(created.name()).isEqualTo("Example Telecom");
        assertThat(created.amount()).isEqualTo(eur("12.34"));
        assertThat(created.counterpartyName()).isNull();
        assertThat(created.counterpartyIban()).isNull();
        assertThat(created.accountId()).isNull();
        assertThat(created.isPaused()).isFalse();
        assertThat(created.endedOn()).isNull();
    }

    @Test
    void theTotalsSpreadLongerRhythmsEvenlyAndRoundTheMonthUp() {
        add("Example Landlord rent", Scope.PRIVATE, "100.00", Rhythm.MONTHLY, "2026-01-15");
        add("Example Insurance", Scope.PRIVATE, "100.00", Rhythm.QUARTERLY, "2026-03-01");
        add("Example Gym", Scope.PRIVATE, "1234.56", Rhythm.YEARLY, "2026-09-01");

        FixedCostSummary summary = fixedCosts.summary(Scope.PRIVATE);

        assertThat(summary.perYear()).isEqualTo(eur("2834.56"));
        assertThat(summary.perMonth()).as("236.213... rounded up").isEqualTo(eur("236.22"));
        assertThat(summary.running()).isEqualTo(3);
    }

    @Test
    void theTotalsOfTheTwoScopesNeverMix() {
        add("Example Landlord rent", Scope.PRIVATE, "100.00", Rhythm.MONTHLY, "2026-01-15");
        add("Example Client BV software", Scope.BUSINESS, "50.00", Rhythm.MONTHLY, "2026-01-15");

        assertThat(fixedCosts.summary(Scope.PRIVATE).perYear()).isEqualTo(eur("1200.00"));
        assertThat(fixedCosts.summary(Scope.BUSINESS).perYear()).isEqualTo(eur("600.00"));
        assertThat(fixedCosts.summary(Scope.BUSINESS).perMonth()).isEqualTo(eur("50.00"));
    }

    @Test
    void anEmptyScopeHasZeroTotalsAndNothingToCome() {
        FixedCostSummary summary = fixedCosts.summary(Scope.BUSINESS);

        assertThat(summary.perMonth()).isEqualTo(Money.zero());
        assertThat(summary.perYear()).isEqualTo(Money.zero());
        assertThat(summary.hasStillToCome()).isFalse();
        assertThat(summary.stillToComeTotal()).isEqualTo(Money.zero());
    }

    @Test
    void pausedAndEndedFixedCostsAreListedButNotCounted() {
        FixedCost paused = add("Example Gym", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-15");
        FixedCost ended = add("Example Telecom", Scope.PRIVATE, "20.00", Rhythm.MONTHLY, "2026-01-15");
        add("Example Landlord rent", Scope.PRIVATE, "100.00", Rhythm.MONTHLY, "2026-01-15");
        fixedCosts.pause(paused.id());
        fixedCosts.end(ended.id(), date("2026-05-31"));

        FixedCostSummary summary = fixedCosts.summary(Scope.PRIVATE);

        assertThat(summary.perYear()).isEqualTo(eur("1200.00"));
        assertThat(summary.running()).isEqualTo(1);
        assertThat(fixedCosts.months(Scope.PRIVATE)).extracting(FixedCostMonth::status)
                .containsExactlyInAnyOrder(Status.STILL_TO_COME, Status.PAUSED, Status.ENDED);
    }

    // ----- the charges still to come (issue #122)

    @Test
    void chargesToComeListsEveryChargeStillToComeByDateWithTheStatusRulesOfThisMonth() {
        clock.set(date("2026-06-10"));
        FixedCost paid = add("Example Energy", Scope.PRIVATE, "80.00", Rhythm.MONTHLY, "2026-01-20");
        FixedCost skipped = add("Example Telecom", Scope.PRIVATE, "25.00", Rhythm.MONTHLY, "2026-01-21");
        FixedCost paused = add("Example Gym", Scope.PRIVATE, "30.00", Rhythm.MONTHLY, "2026-01-22");
        FixedCost late = add("Example Insurance", Scope.PRIVATE, "40.00", Rhythm.MONTHLY, "2026-01-05");
        add("Example Landlord rent", Scope.PRIVATE, "900.00", Rhythm.YEARLY, "2025-08-15");
        add("Business hosting", Scope.BUSINESS, "12.00", Rhythm.MONTHLY, "2026-01-25");
        fixedCosts.tick(paid.id());
        fixedCosts.skip(skipped.id(), java.time.YearMonth.of(2026, 6));
        fixedCosts.pause(paused.id());

        List<FixedCostMonth> coming = fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-10"), date("2026-09-30"));

        assertThat(coming).as("June: Energy is ticked, Telecom skipped, Gym paused; Insurance is overdue; a tick or a skip is for one month")
                .extracting(m -> m.expected().orElseThrow() + " " + m.cost().name()).containsExactly(
                        "2026-06-05 Example Insurance", "2026-07-05 Example Insurance", "2026-07-20 Example Energy",
                        "2026-07-21 Example Telecom", "2026-08-05 Example Insurance", "2026-08-15 Example Landlord rent",
                        "2026-08-20 Example Energy", "2026-08-21 Example Telecom", "2026-09-05 Example Insurance",
                        "2026-09-20 Example Energy", "2026-09-21 Example Telecom");
        assertThat(coming.getFirst().cost().id()).isEqualTo(late.id());
        assertThat(coming.getFirst().overdue()).as("unpaid and dated before today").isTrue();
        assertThat(coming.get(1).overdue()).isFalse();
    }

    @Test
    void chargesToComeStopsAtTheEndDateAndFollowsTheRhythm() {
        clock.set(date("2026-06-10"));
        FixedCost ends = add("Example Gym", Scope.PRIVATE, "30.00", Rhythm.MONTHLY, "2026-01-22");
        fixedCosts.end(ends.id(), date("2026-07-31"));
        add("Example Insurance", Scope.PRIVATE, "400.00", Rhythm.HALF_YEARLY, "2025-12-15");

        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-10"), date("2026-12-31")))
                .extracting(m -> m.expected().orElseThrow() + " " + m.cost().name())
                .containsExactly("2026-06-15 Example Insurance", "2026-06-22 Example Gym", "2026-07-22 Example Gym",
                        "2026-12-15 Example Insurance");
        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-10"), date("2026-06-21")))
                .extracting(m -> m.cost().name()).containsExactly("Example Insurance");
    }

    // ----- this month, moving the clock

    @Test
    void aMonthlyCostIsStillToComeThroughTheMonthUntilTickedAndStartsAgainNextMonth() {
        FixedCost rent = rent(); // charged on the 15th
        for (String day : new String[] {"2026-06-01", "2026-06-14", "2026-06-15", "2026-06-16", "2026-06-30"}) {
            clock.set(date(day));
            FixedCostMonth month = fixedCosts.month(rent.id());
            assertThat(month.status()).as(day).isEqualTo(Status.STILL_TO_COME);
            assertThat(month.expected()).contains(date("2026-06-15"));
            assertThat(month.nextDue()).contains(date("2026-07-15"));
        }

        clock.set(date("2026-06-20"));
        fixedCosts.tick(rent.id());
        assertThat(status(rent)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.summary(Scope.PRIVATE).hasStillToCome()).isFalse();

        fixedCosts.untick(rent.id());
        assertThat(status(rent)).isEqualTo(Status.STILL_TO_COME);
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).hasSize(1);
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToComeTotal()).isEqualTo(eur("1234.56"));

        fixedCosts.tick(rent.id());
        clock.set(date("2026-07-01"));
        assertThat(status(rent)).as("a new month has no tick").isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void theLastDayOfAShortMonthIsWhereAChargeOnThe31stFalls() {
        FixedCost cost = add("Example Insurance", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-31");
        clock.set(date("2026-02-10"));

        assertThat(fixedCosts.month(cost.id()).expected()).contains(date("2026-02-28"));
        assertThat(fixedCosts.month(cost.id()).nextDue()).contains(date("2026-03-31"));
    }

    @Test
    void aYearlyCostDueInJanuaryIsNotToComeInDecemberAndIsOnTheFirstOfJanuary() {
        FixedCost yearly = add("Example Gym", Scope.PRIVATE, "120.00", Rhythm.YEARLY, "2025-01-10");

        clock.set(date("2026-12-31"));
        FixedCostMonth december = fixedCosts.month(yearly.id());
        assertThat(december.status()).isEqualTo(Status.NOT_THIS_MONTH);
        assertThat(december.expected()).isEmpty();
        assertThat(december.nextDue()).contains(date("2027-01-10"));
        assertThat(fixedCosts.summary(Scope.PRIVATE).hasStillToCome()).isFalse();

        clock.set(date("2027-01-01"));
        FixedCostMonth january = fixedCosts.month(yearly.id());
        assertThat(january.status()).isEqualTo(Status.STILL_TO_COME);
        assertThat(january.expected()).contains(date("2027-01-10"));
        assertThat(january.nextDue()).contains(date("2028-01-10"));
    }

    @Test
    void aQuarterlyCostIsToComeOnlyInItsMonths() {
        FixedCost quarterly = add("Example Insurance", Scope.BUSINESS, "100.00", Rhythm.QUARTERLY, "2026-03-15");

        clock.set(date("2026-06-01"));
        assertThat(status(quarterly)).isEqualTo(Status.STILL_TO_COME);
        clock.set(date("2026-07-01"));
        assertThat(status(quarterly)).isEqualTo(Status.NOT_THIS_MONTH);
        clock.set(date("2026-09-01"));
        assertThat(status(quarterly)).isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void aCostThatStartsLaterThisMonthIsToComeAndOneThatStartsNextMonthIsNot() {
        FixedCost thisMonth = add("Example Telecom", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-06-20");
        FixedCost nextMonth = add("Example Gym", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-07-02");

        assertThat(status(thisMonth)).isEqualTo(Status.STILL_TO_COME);
        FixedCostMonth later = fixedCosts.month(nextMonth.id());
        assertThat(later.status()).isEqualTo(Status.NOT_THIS_MONTH);
        assertThat(later.nextDue()).contains(date("2026-07-02"));
    }

    @Test
    void aCostEndedBeforeItsChargeIsNotToComeAndOneEndedAfterItIs() {
        FixedCost early = add("Example Telecom", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-15");
        FixedCost late = add("Example Gym", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-15");
        clock.set(date("2026-06-05"));

        fixedCosts.end(early.id(), date("2026-06-10"));
        fixedCosts.end(late.id(), date("2026-06-20"));

        assertThat(status(early)).as("the end date is still ahead, but the charge falls after it").isEqualTo(Status.NOT_THIS_MONTH);
        assertThat(fixedCosts.month(early.id()).nextDue()).as("nothing is charged after the end date").isEmpty();
        clock.set(date("2026-06-11"));
        assertThat(status(early)).isEqualTo(Status.ENDED);
        assertThat(status(late)).isEqualTo(Status.STILL_TO_COME);
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).extracting(m -> m.cost().name()).containsExactly("Example Gym");
    }

    @Test
    void aCostEndedTodayStillHasTodaysChargeToCome() {
        FixedCost rent = rent(); // charged on the 15th
        clock.set(date("2026-06-15"));

        fixedCosts.end(rent.id(), null);

        assertThat(status(rent)).as("the end date is the last day it may be charged").isEqualTo(Status.STILL_TO_COME);
        fixedCosts.tick(rent.id());
        assertThat(status(rent)).isEqualTo(Status.PAID);
        clock.set(date("2026-06-16"));
        assertThat(status(rent)).isEqualTo(Status.ENDED);
        refuse(Reason.ENDED, () -> fixedCosts.tick(rent.id()));
    }

    @Test
    void aChargeWhoseDateHasPassedWithoutATickIsFlaggedOverdueUntilTicked() {
        FixedCost rent = rent(); // charged on the 15th
        clock.set(date("2026-06-15"));
        assertThat(fixedCosts.month(rent.id()).overdue()).as("due today is not late").isFalse();
        clock.set(date("2026-06-16"));
        assertThat(fixedCosts.month(rent.id()).overdue()).isTrue();
        assertThat(fixedCosts.month(rent.id()).status()).isEqualTo(Status.STILL_TO_COME);

        fixedCosts.tick(rent.id());

        assertThat(fixedCosts.month(rent.id()).overdue()).isFalse();
    }

    @Test
    void resumingAPausedCostKeepsAnEndDateStillAheadAndResumingARunningOneIsRefused() {
        FixedCost rent = rent();
        fixedCosts.end(rent.id(), date("2026-12-31"));
        refuse(Reason.NOT_PAUSED_OR_ENDED, () -> fixedCosts.resume(rent.id()));
        fixedCosts.pause(rent.id());

        fixedCosts.resume(rent.id());

        assertThat(fixedCosts.get(rent.id()).endedOn()).isEqualTo(date("2026-12-31"));
        assertThat(fixedCosts.get(rent.id()).isPaused()).isFalse();
    }

    @Test
    void theOnesStillToComeAreOrderedByExpectedDate() {
        add("Example Telecom", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-25");
        add("Example Gym", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-05");
        add("Example Energy", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-15");

        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).extracting(m -> m.cost().name())
                .containsExactly("Example Gym", "Example Energy", "Example Telecom");
    }

    // ----- pause, resume, end, edit

    @Test
    void aPausedCostIsNotToComeAndNotCountedAndResumingBringsBothBack() {
        FixedCost rent = rent();
        fixedCosts.pause(rent.id());

        assertThat(status(rent)).isEqualTo(Status.PAUSED);
        assertThat(fixedCosts.summary(Scope.PRIVATE).hasStillToCome()).isFalse();
        assertThat(fixedCosts.summary(Scope.PRIVATE).perYear()).isEqualTo(Money.zero());

        fixedCosts.resume(rent.id());
        assertThat(status(rent)).isEqualTo(Status.STILL_TO_COME);
        assertThat(fixedCosts.summary(Scope.PRIVATE).perYear()).isEqualTo(eur("14814.72"));
    }

    @Test
    void anEndedCostCanBeResumedAndIsThenRunningAgain() {
        FixedCost rent = rent();
        fixedCosts.end(rent.id(), null);
        assertThat(fixedCosts.get(rent.id()).endedOn()).isEqualTo(date("2026-06-01"));
        clock.set(date("2026-06-02"));
        assertThat(status(rent)).isEqualTo(Status.ENDED);

        fixedCosts.resume(rent.id());

        assertThat(fixedCosts.get(rent.id()).endedOn()).isNull();
        assertThat(status(rent)).isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void ticksSurvivePauseResumeAndEditsOfDayRhythmAndAmount() {
        FixedCost rent = rent();
        fixedCosts.tick(rent.id());

        fixedCosts.pause(rent.id());
        fixedCosts.resume(rent.id());
        assertThat(status(rent)).isEqualTo(Status.PAID);

        fixedCosts.update(rent.id(), "Example Landlord rent", Scope.PRIVATE, eur("1300.00"), Rhythm.MONTHLY, date("2026-01-28"), null, null, null);
        assertThat(status(rent)).isEqualTo(Status.PAID);

        fixedCosts.update(rent.id(), "Example Landlord rent", Scope.PRIVATE, eur("1300.00"), Rhythm.QUARTERLY, date("2026-03-28"), null, null, null);
        assertThat(status(rent)).as("June is a quarterly month from March").isEqualTo(Status.PAID);
    }

    @Test
    void ticksGoWhenTheFixedCostIsRemoved() {
        FixedCost rent = rent();
        fixedCosts.tick(rent.id());

        fixedCosts.remove(rent.id());

        assertThat(fixedCosts.find(rent.id())).isEmpty();
        assertThat(jdbc.sql("select count(*) from fixed_cost_paid").query(Integer.class).single()).isZero();
    }

    @Test
    void updateChangesTheFieldsAndKeepsAnAccountThatWasArchivedSince() {
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        FixedCost rent = fixedCosts.create("Example Landlord rent", Scope.PRIVATE, eur("1234.56"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Landlord", "nl10 shop 0000 000101", everyday.id());
        assertThat(rent.counterpartyIban()).isEqualTo("NL10SHOP0000000101");
        accounts.archive(everyday.id());

        FixedCost changed = fixedCosts.update(rent.id(), "Rent", Scope.PRIVATE, eur("1300.00"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Landlord", "NL10SHOP0000000101", everyday.id());

        assertThat(changed.name()).isEqualTo("Rent");
        assertThat(changed.amount()).isEqualTo(eur("1300.00"));
        assertThat(changed.accountId()).isEqualTo(everyday.id());
        assertThat(changed.changedAt()).isNotNull();
    }

    // ----- refusals

    @Test
    void tickingIsRefusedWithoutAChargeThisMonthOrWhenPausedOrEnded() {
        FixedCost yearly = add("Example Gym", Scope.PRIVATE, "120.00", Rhythm.YEARLY, "2026-03-10");
        refuse(Reason.NO_CHARGE_THIS_MONTH, () -> fixedCosts.tick(yearly.id()));
        refuse(Reason.NO_CHARGE_THIS_MONTH, () -> fixedCosts.untick(yearly.id()));

        FixedCost paused = rent();
        fixedCosts.pause(paused.id());
        refuse(Reason.PAUSED, () -> fixedCosts.tick(paused.id()));

        FixedCost ended = add("Example Telecom", Scope.PRIVATE, "10.00", Rhythm.MONTHLY, "2026-01-15");
        fixedCosts.end(ended.id(), date("2026-05-31"));
        refuse(Reason.ENDED, () -> fixedCosts.tick(ended.id()));

        assertThat(jdbc.sql("select count(*) from fixed_cost_paid").query(Integer.class).single()).isZero();
    }

    @Test
    void anAccountOfTheOtherScopeOrAnArchivedOneOrAMissingOneIsRefusedAtCreation() {
        Account business = accounts.addManual("Example Client BV account", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        Account archived = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        accounts.archive(archived.id());

        refuse(Reason.ACCOUNT_OUT_OF_SCOPE, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, date("2026-06-01"), null, null, business.id()));
        refuse(Reason.ACCOUNT_ARCHIVED, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, date("2026-06-01"), null, null, archived.id()));
        refuse(Reason.ACCOUNT_NOT_FOUND, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, date("2026-06-01"), null, null, 9999L));

        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Integer.class).single()).isZero();
    }

    @Test
    void invalidInputIsRefusedWithItsOwnReasonAndStoresNothing() {
        LocalDate day = date("2026-06-01");
        refuse(Reason.NAME_REQUIRED, () -> fixedCosts.create("  ", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, day, null, null, null));
        refuse(Reason.NAME_TOO_LONG, () -> fixedCosts.create("x".repeat(101), Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, day, null, null, null));
        refuse(Reason.AMOUNT_NOT_POSITIVE, () -> fixedCosts.create("Rent", Scope.PRIVATE, Money.zero(), Rhythm.MONTHLY, day, null, null, null));
        refuse(Reason.AMOUNT_NOT_POSITIVE, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("-1.00"), Rhythm.MONTHLY, day, null, null, null));
        refuse(Reason.AMOUNT_TOO_LARGE, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("100000000.01"), Rhythm.MONTHLY, day, null, null, null));
        refuse(Reason.INVALID_RHYTHM, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), null, day, null, null, null));
        refuse(Reason.INVALID_SCOPE, () -> fixedCosts.create("Rent", null, eur("1.00"), Rhythm.MONTHLY, day, null, null, null));
        refuse(Reason.FIRST_DUE_REQUIRED, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, null, null, null, null));
        refuse(Reason.FIRST_DUE_TOO_FAR, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, day.plusYears(51), null, null, null));
        refuse(Reason.COUNTERPARTY_TOO_LONG, () -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, day, "x".repeat(101), null, null));
        assertThatThrownBy(() -> fixedCosts.create("Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, day, null, "not an iban", null))
                .isInstanceOfSatisfying(AccountException.class, e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.IBAN_INVALID));

        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Integer.class).single()).isZero();
    }

    @Test
    void theRhythmAndScopeCodesOfAnUnknownValueAreRefused() {
        assertThatThrownBy(() -> Rhythm.parse("weekly")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Scope.parse("family")).isInstanceOf(AccountException.class);
    }

    @Test
    void aFirstChargeInThePastIsFine() {
        FixedCost old = add("Example Landlord rent", Scope.PRIVATE, "1.00", Rhythm.MONTHLY, "2020-01-01");

        assertThat(old.firstDue()).isEqualTo(date("2020-01-01"));
        assertThat(status(old)).isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void endingBeforeTheFirstChargeIsRefusedAndAnEndedCostIsNotEdited() {
        FixedCost rent = rent();
        refuse(Reason.END_BEFORE_FIRST_DUE, () -> fixedCosts.end(rent.id(), date("2025-12-31")));
        assertThat(fixedCosts.get(rent.id()).endedOn()).isNull();

        fixedCosts.end(rent.id(), date("2026-05-31"));
        refuse(Reason.ENDED, () -> fixedCosts.update(rent.id(), "Rent", Scope.PRIVATE, eur("1.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null));
        refuse(Reason.ENDED, () -> fixedCosts.pause(rent.id()));
        refuse(Reason.ENDED, () -> fixedCosts.remove(rent.id()));
        assertThat(fixedCosts.get(rent.id()).name()).isEqualTo("Example Landlord rent");
    }

    @Test
    void pausingTwiceResumingARunningOneAndAnUnknownIdAreRefused() {
        FixedCost rent = rent();
        refuse(Reason.NOT_PAUSED_OR_ENDED, () -> fixedCosts.resume(rent.id()));
        fixedCosts.pause(rent.id());
        refuse(Reason.ALREADY_PAUSED, () -> fixedCosts.pause(rent.id()));
        refuse(Reason.NOT_FOUND, () -> fixedCosts.get(4711));
    }

    @Test
    void nothingHereTouchesTransactionsOrBalances() {
        rent();

        assertThat(jdbc.sql("select count(*) from transactions").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from balance").query(Integer.class).single()).isZero();
    }

    // ----- matching against transactions (issue #63)

    private static final String ENERGY_IBAN = "NL10SHOP0000000101";

    private Account everyday() {
        return accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    private long pay(Account account, String day, long cents, TransactionStatus status, String name, String iban, String reference) {
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(date(day), null, cents, "EUR", name, iban,
                "Fictional payment", status, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long paidEnergy(Account account, String day, long cents, String reference) {
        return pay(account, day, cents, TransactionStatus.BOOKED, "Example Energy", ENERGY_IBAN, reference);
    }

    /** A monthly fixed cost of 100.00 charged on the 15th, matched by IBAN; today is 12 June. */
    private FixedCost energy() {
        clock.set(date("2026-06-12"));
        return fixedCosts.create("Example Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), "Example Energy",
                ENERGY_IBAN, null);
    }

    private int links() {
        return jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single();
    }

    @Test
    void aBookedPaymentOfTheRightCounterpartyAndAmountMarksTheMonthPaidAndIsShown() {
        Account account = everyday();
        FixedCost cost = energy();
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);
        long payment = paidEnergy(account, "2026-06-15", -10000, "REF-1");

        assertThat(fixedCosts.matchPayments()).isEqualTo(1);

        FixedCostMonth month = fixedCosts.month(cost.id());
        assertThat(month.status()).isEqualTo(Status.PAID);
        assertThat(month.byHand()).isFalse();
        assertThat(month.payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(payment));
        assertThat(fixedCosts.summary(Scope.PRIVATE).hasStillToCome()).isFalse();
    }

    @Test
    void theIbanDecidesWhenThereIsOneAndTheNameIsThenIgnored() {
        Account account = everyday();
        FixedCost cost = energy();
        pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, "Example Energy", "NL80SHOP0000000102", "REF-OTHER");
        fixedCosts.matchPayments();
        assertThat(status(cost)).as("same name, another IBAN").isEqualTo(Status.STILL_TO_COME);

        pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, "Another Name", " nl10shop 0000000101 ", "REF-IBAN");
        fixedCosts.matchPayments();
        assertThat(status(cost)).as("same IBAN, another name and spacing").isEqualTo(Status.PAID);
    }

    @Test
    void withoutAnIbanTheNameMustBeEqualAfterNormalising() {
        clock.set(date("2026-06-12"));
        Account account = everyday();
        FixedCost cost = fixedCosts.create("Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), "Example Energy", null,
                null);
        pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, "Example Energy BV", null, "REF-BV");
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);

        pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, "  example   ENERGY ", null, "REF-NAME");
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @ParameterizedTest(name = "{0} cents against 100.00: {1}")
    @CsvSource({"-8999,false", "-9000,true", "-10000,true", "-11000,true", "-11001,false"})
    void theAmountMustBeWithinATenthOfTheFixedCostInCents(long cents, boolean matches) {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", cents, "REF-1");

        fixedCosts.matchPayments();

        // Only a charge within a tenth is linked; one beyond it still marks the month paid, as an arrived charge (issue #384).
        assertThat(links()).isEqualTo(matches ? 1 : 0);
        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.month(cost.id()).payment()).isPresent();
    }

    @ParameterizedTest(name = "booked {0}, expected 15 June: {1}")
    @CsvSource({"2026-06-07,false", "2026-06-08,true", "2026-06-15,true", "2026-06-22,true", "2026-06-23,false"})
    void theBookingDateMustBeWithinSevenDaysOfTheExpectedDateBothEndsIncluded(String booked, boolean matches) {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, booked, -10000, "REF-1");
        clock.set(date("2026-06-23"));

        fixedCosts.matchPayments();

        assertThat(status(cost)).isEqualTo(matches ? Status.PAID : Status.STILL_TO_COME);
    }

    @Test
    void aChargeAtTheEndOfTheMonthBelongsToTheNextMonthsOccurrence() {
        Account account = everyday();
        clock.set(date("2026-11-27"));
        FixedCost rent = fixedCosts.create("Example Landlord rent", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-01"), null,
                "NL53SHOP0000000103", null);
        pay(account, "2026-11-29", -10000, TransactionStatus.BOOKED, "Example Landlord", "NL53SHOP0000000103", "REF-NOV");

        fixedCosts.matchPayments();

        assertThat(jdbc.sql("select month from fixed_cost_match").query(String.class).list()).containsExactly("2026-12");
        assertThat(status(rent)).as("November's occurrence (1 November) is not marked by it").isEqualTo(Status.STILL_TO_COME);
        clock.set(date("2026-12-01"));
        assertThat(status(rent)).as("shown paid once December is the current month").isEqualTo(Status.PAID);
    }

    @Test
    void pendingIncomingOtherScopeOtherAccountAndWrongCurrencyDoNotMatchButAnArchivedAccountOfTheScopeDoes() {
        Account account = everyday();
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        FixedCost cost = energy();
        pay(account, "2026-06-15", -10000, TransactionStatus.PENDING, "Example Energy", ENERGY_IBAN, "REF-PENDING");
        paidEnergy(account, "2026-06-15", 10000, "REF-INCOMING");
        paidEnergy(business, "2026-06-15", -10000, "REF-BUSINESS");
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);

        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        FixedCost fromEveryday = fixedCosts.create("From everyday", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                ENERGY_IBAN, account.id());
        paidEnergy(savings, "2026-06-15", -10000, "REF-SAVINGS");
        fixedCosts.matchPayments();
        assertThat(status(fromEveryday)).as("another account than the one it is tied to").isEqualTo(Status.STILL_TO_COME);
        assertThat(status(cost)).as("the scope-wide one takes the savings payment").isEqualTo(Status.PAID);

        accounts.archive(savings.id());
        FixedCost another = fixedCosts.create("Another", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null, ENERGY_IBAN,
                null);
        fixedCosts.remove(cost.id());
        fixedCosts.matchPayments();
        assertThat(status(another)).as("a payment on an archived account of the scope still counts").isEqualTo(Status.PAID);
    }

    @Test
    void aFixedCostWithNoCounterpartyAndAPausedOrEndedOneAreNeverMatched() {
        Account account = everyday();
        clock.set(date("2026-06-12"));
        FixedCost nothing = fixedCosts.create("By hand", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        FixedCost paused = fixedCosts.create("Paused", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null, ENERGY_IBAN,
                null);
        fixedCosts.pause(paused.id());
        paidEnergy(account, "2026-06-15", -10000, "REF-1");

        assertThat(fixedCosts.matchPayments()).isZero();
        assertThat(status(nothing)).isEqualTo(Status.STILL_TO_COME);
        assertThat(status(paused)).isEqualTo(Status.PAUSED);
        assertThat(links()).isZero();
    }

    @Test
    void oneTransactionMarksOnlyTheClosestFixedCostAndTheIndexRefusesASecondLink() {
        Account account = everyday();
        clock.set(date("2026-06-12"));
        FixedCost twenty = fixedCosts.create("Example Telecom 20", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                "NL80SHOP0000000102", null);
        FixedCost twentyOne = fixedCosts.create("Example Telecom 21", Scope.PRIVATE, eur("21.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                "NL80SHOP0000000102", null);
        long payment = pay(account, "2026-06-15", -2000, TransactionStatus.BOOKED, "Example Telecom", "NL80SHOP0000000102", "REF-T");

        assertThat(fixedCosts.matchPayments()).isEqualTo(1);

        assertThat(status(twenty)).isEqualTo(Status.PAID);
        assertThat(status(twentyOne)).isEqualTo(Status.STILL_TO_COME);
        assertThatThrownBy(() -> jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at) values (?, '2026-06', ?, 'x')")
                .params(twentyOne.id(), payment).update()).hasMessageContaining("UNIQUE constraint failed: fixed_cost_match.transaction_id");
    }

    @Test
    void matchingTwiceStoresNothingTwiceAndALaterCloserPaymentDoesNotMoveALink() {
        Account account = everyday();
        FixedCost cost = energy();
        long first = paidEnergy(account, "2026-06-13", -9500, "REF-FIRST");
        assertThat(fixedCosts.matchPayments()).isEqualTo(1);
        assertThat(fixedCosts.matchPayments()).isZero();

        paidEnergy(account, "2026-06-15", -10000, "REF-CLOSER");
        assertThat(fixedCosts.matchPayments()).isZero();

        assertThat(fixedCosts.month(cost.id()).payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(first));
        assertThat(links()).isEqualTo(1);
    }

    @Test
    void aTickStaysPaidByHandWithAndWithoutAMatchAndAMatchNeverOverridesIt() {
        Account account = everyday();
        FixedCost cost = energy();
        fixedCosts.tick(cost.id());
        assertThat(fixedCosts.month(cost.id()).byHand()).isTrue();
        assertThat(status(cost)).as("no transaction matches").isEqualTo(Status.PAID);

        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();

        FixedCostMonth month = fixedCosts.month(cost.id());
        assertThat(month.status()).isEqualTo(Status.PAID);
        assertThat(month.byHand()).isTrue();
        assertThat(month.payment()).as("paid by hand, not by the match").isEmpty();
    }

    @Test
    void anUntickOfAMatchedMonthWinsOverTheMatchUntilTheOwnerTicksAgain() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.PAID);

        fixedCosts.untick(cost.id());
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);
        fixedCosts.matchPayments();
        assertThat(status(cost)).as("a later run does not mark it paid again").isEqualTo(Status.STILL_TO_COME);
        assertThat(links()).as("the transaction is not offered to another fixed cost").isEqualTo(1);

        fixedCosts.tick(cost.id());
        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(jdbc.sql("select count(*) from fixed_cost_unpaid").query(Integer.class).single()).isZero();
    }

    @Test
    void anUntickWithNeitherALinkNorATickWritesNothingSoALaterPaymentStillMarksIt() {
        Account account = everyday();
        FixedCost cost = energy();

        fixedCosts.untick(cost.id());
        assertThat(jdbc.sql("select count(*) from fixed_cost_unpaid").query(Integer.class).single()).isZero();

        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @Test
    void changingTheAmountMatchesAgainButTheOwnersUntickSurvivesTheUpdate() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.PAID);

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), eur("200.00"), cost.rhythm(), cost.firstDue(), cost.counterpartyName(),
                cost.counterpartyIban(), null);
        assertThat(links()).as("the link no longer fits").isZero();
        assertThat(status(cost)).as("the charge has still arrived (issue #384)").isEqualTo(Status.PAID);
        assertThat(fixedCosts.month(cost.id()).isPaidByMatch()).isTrue();

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), eur("100.00"), cost.rhythm(), cost.firstDue(), cost.counterpartyName(),
                cost.counterpartyIban(), null);
        assertThat(status(cost)).as("and fits again").isEqualTo(Status.PAID);
        fixedCosts.untick(cost.id());
        fixedCosts.update(cost.id(), cost.name(), cost.scope(), eur("100.00"), cost.rhythm(), cost.firstDue(), cost.counterpartyName(),
                cost.counterpartyIban(), null);
        assertThat(status(cost)).as("the untick survived").isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void creatingAFixedCostMatchesAPaymentThatIsAlreadyThere() {
        Account account = everyday();
        clock.set(date("2026-06-12"));
        paidEnergy(account, "2026-06-10", -10000, "REF-1");

        FixedCost cost = fixedCosts.create("Example Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                ENERGY_IBAN, null);

        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @Test
    void removingAFixedCostRemovesItsLinksAndUntickedMonthsAndABankDeliveryStillRemovesPendingRows() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        fixedCosts.untick(cost.id());

        fixedCosts.remove(cost.id());

        assertThat(links()).isZero();
        assertThat(jdbc.sql("select count(*) from fixed_cost_unpaid").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from transactions").query(Integer.class).single()).as("the payment stays").isEqualTo(1);
    }

    @Test
    void theAgeOfStillToComeIsTheOldestLatestDeliveryOfTheAccountsInvolved() {
        Account everyday = everyday();
        Account second = accounts.addManual("Second", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        FixedCost cost = energy();
        assertThat(fixedCosts.summary(Scope.PRIVATE).basis()).hasValueSatisfying(b -> {
            assertThat(b.accountIds()).as("accounts that never hold a transaction cannot deliver one (issue #703)").isEmpty();
            assertThat(b.oldestDelivery()).as("nothing delivered yet").isEmpty();
        });

        clock.set(date("2026-06-10"));
        pay(everyday, "2026-06-01", -500, TransactionStatus.BOOKED, "Corner Grocery", "NL80SHOP0000000102", "REF-A");
        clock.set(date("2026-06-12"));
        pay(second, "2026-06-01", -500, TransactionStatus.BOOKED, "Corner Grocery", "NL80SHOP0000000102", "REF-B");

        assertThat(fixedCosts.summary(Scope.PRIVATE).basis().orElseThrow().accountIds()).containsExactlyInAnyOrder(everyday.id(), second.id());
        assertThat(fixedCosts.summary(Scope.PRIVATE).basis().orElseThrow().oldestDelivery())
                .contains(date("2026-06-10").atTime(12, 0).toInstant(ZoneOffset.UTC));

        FixedCost tied = fixedCosts.create("Tied", Scope.PRIVATE, eur("5.00"), Rhythm.MONTHLY, date("2026-01-20"), null, "NL53SHOP0000000103",
                second.id());
        fixedCosts.remove(cost.id());
        assertThat(fixedCosts.summary(Scope.PRIVATE).basis().orElseThrow().accountIds()).containsExactly(second.id());
        assertThat(tied.accountId()).isEqualTo(second.id());
    }

    @Test
    void aFixedCostTiedToAManualAccountCountsOnlyOnceTheAccountHoldsATransaction() {
        Account tied = accounts.addManual("Tied", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        fixedCosts.create("Tied", Scope.PRIVATE, eur("5.00"), Rhythm.MONTHLY, date("2026-01-20"), null, "NL53SHOP0000000103", tied.id());

        assertThat(fixedCosts.summary(Scope.PRIVATE).basis().orElseThrow().accountIds()).isEmpty();

        clock.set(date("2026-06-10"));
        pay(tied, "2026-06-01", -500, TransactionStatus.BOOKED, "Corner Grocery", "NL80SHOP0000000102", "REF-T");

        assertThat(fixedCosts.summary(Scope.PRIVATE).basis().orElseThrow().accountIds()).containsExactly(tied.id());
    }

    @Test
    void aScopeWhereNothingCanBeMatchedHasNoBasis() {
        clock.set(date("2026-06-12"));
        everyday();
        fixedCosts.create("By hand", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);

        assertThat(fixedCosts.summary(Scope.PRIVATE).basis()).isEmpty();
    }

    // ----- the three fixes from the review of #63 (issue #22)

    @Test
    void savingAFixedCostKeepsTheLinkOfAMonthTheOwnerUntickedSoItsPaymentCannotMatchAnotherOne() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        fixedCosts.untick(cost.id());
        FixedCost twin = fixedCosts.create("Example Energy twin", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                ENERGY_IBAN, null);
        assertThat(status(twin)).as("the transaction stays with the first one").isEqualTo(Status.STILL_TO_COME);

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), cost.amount(), cost.rhythm(), cost.firstDue(), cost.counterpartyName(),
                cost.counterpartyIban(), null);

        assertThat(links()).isEqualTo(1);
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);
        assertThat(status(twin)).as("the twin did not get the payment").isEqualTo(Status.STILL_TO_COME);

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), cost.amount(), cost.rhythm(), cost.firstDue(), "Example Energy Renamed",
                cost.counterpartyIban(), null);

        assertThat(links()).as("also after a change of a field that matching uses").isEqualTo(1);
        assertThat(status(twin)).isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void savingWithOnlyTheNameChangedKeepsEveryLink() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        String matchedAt = jdbc.sql("select matched_at from fixed_cost_match").query(String.class).single();
        clock.set(date("2026-06-13"));

        fixedCosts.update(cost.id(), "Example Energy (home)", cost.scope(), cost.amount(), cost.rhythm(), cost.firstDue(),
                cost.counterpartyName(), cost.counterpartyIban(), null);

        assertThat(jdbc.sql("select matched_at from fixed_cost_match").query(String.class).single()).as("not dropped and linked again")
                .isEqualTo(matchedAt);
        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @Test
    void aBankCorrectionOfALinkedPaymentKeepsTheLinkAndFlagsAPriceChangeOnlyBeyondTheTolerance() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        assertThat(fixedCosts.flags()).isEmpty();

        paidEnergy(account, "2026-06-15", -15000, "REF-1");
        fixedCosts.matchPayments();

        assertThat(links()).isEqualTo(1);
        FixedCostMonth month = fixedCosts.month(cost.id());
        assertThat(month.status()).isEqualTo(Status.PAID);
        assertThat(month.isPaidByMatch()).isTrue();
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> {
            assertThat(flag.kind()).isEqualTo(FixedCostFlag.Kind.PRICE_CHANGE);
            assertThat(flag.charged()).contains(eur("150.00"));
        });

        paidEnergy(account, "2026-06-15", -10500, "REF-1");
        assertThat(fixedCosts.flags()).as("5.00 more is within a tenth").isEmpty();
        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    // ----- the previous month's occurrence (issue #22)

    @Test
    void aPaymentBookedAfterTheMonthEndedStillLinksToThePreviousMonthsOccurrenceWithinTheWindow() {
        Account account = everyday();
        clock.set(date("2026-12-02"));
        fixedCosts.create("Example Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-28"), null, ENERGY_IBAN, null);
        paidEnergy(account, "2026-12-02", -10000, "REF-1");
        paidEnergy(account, "2026-12-06", -10000, "REF-2");

        fixedCosts.matchPayments();

        assertThat(jdbc.sql("select month from fixed_cost_match order by month").query(String.class).list())
                .as("2 Dec links to 28 Nov; 6 Dec is 8 days after it and links to nothing before 28 Dec's window opens")
                .containsExactly("2026-11");
    }

    // ----- back-filling past months (issue #69). Today is 2026-06-20; Example Telecom is 12.34 monthly, first charge 2026-01-15.

    private long telecom(Account account, String day, long cents, String reference) {
        return pay(account, day, cents, TransactionStatus.BOOKED, "Example Telecom", ENERGY_IBAN, reference);
    }

    private FixedCost telecomCost(Rhythm rhythm, String firstDue) {
        return fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("12.34"), rhythm, date(firstDue), null, ENERGY_IBAN, null);
    }

    private List<String> linkedMonths() {
        return jdbc.sql("select month from fixed_cost_match order by month").query(String.class).list();
    }

    @Test
    void creatingAFixedCostLinksEveryPastMonthWhoseChargeIsAlreadyStoredWithinTheWindow() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2026-01-15", -1234, "REF-JAN");
        telecom(account, "2026-02-16", -1234, "REF-FEB");
        telecom(account, "2026-03-08", -1234, "REF-MAR");
        telecom(account, "2026-04-22", -1234, "REF-APR");
        telecom(account, "2026-05-07", -1234, "REF-MAY-EARLY");
        telecom(account, "2026-05-23", -1234, "REF-MAY-LATE");
        telecom(account, "2025-12-15", -1234, "REF-BEFORE");

        telecomCost(Rhythm.MONTHLY, "2026-01-15");

        assertThat(linkedMonths()).as("7 days early and late count, 8 do not, nothing before the first charge")
                .containsExactly("2026-01", "2026-02", "2026-03", "2026-04");
    }

    @Test
    void aYearlyFixedCostLinksOnlyItsOwnOccurrences() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2025-03-01", -1234, "REF-2025");
        telecom(account, "2025-09-01", -1234, "REF-OTHER-MONTH");
        telecom(account, "2026-03-02", -1234, "REF-2026");

        telecomCost(Rhythm.YEARLY, "2025-03-01");

        assertThat(linkedMonths()).containsExactly("2025-03", "2026-03");
    }

    @Test
    void aPastChargeBeyondATenthIsNotLinkedAndRaisesNoFlag() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2026-02-15", -1358, "REF-FEB");

        telecomCost(Rhythm.MONTHLY, "2026-01-15");

        assertThat(linkedMonths()).isEmpty();
        assertThat(fixedCosts.flags()).isEmpty();
    }

    @Test
    void aSkippedOrUntickedPastMonthGetsNoLinkAndAnExistingLinkKeepsItsTransaction() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        FixedCost cost = telecomCost(Rhythm.MONTHLY, "2026-01-15");
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, '2026-01', 'x')").param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-02', 'x')").param(cost.id()).update();
        long march = telecom(account, "2026-03-20", -1300, "REF-MAR-FIRST");
        fixedCosts.matchPayments();
        telecom(account, "2026-01-15", -1234, "REF-JAN");
        telecom(account, "2026-02-15", -1234, "REF-FEB");
        telecom(account, "2026-03-15", -1234, "REF-MAR-CLOSER");

        assertThat(fixedCosts.matchPayments()).isZero();

        assertThat(linkedMonths()).containsExactly("2026-03");
        assertThat(jdbc.sql("select transaction_id from fixed_cost_match").query(Long.class).single()).isEqualTo(march);
    }

    @Test
    void aTransactionLinkedElsewhereIsNotTakenAndTwoCostsOfOneCounterpartyGetOneEachByClosestAmount() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        long near = telecom(account, "2026-02-15", -1234, "REF-NEAR");
        long far = telecom(account, "2026-02-15", -1300, "REF-FAR");

        FixedCost exact = telecomCost(Rhythm.MONTHLY, "2026-01-15");
        FixedCost other = fixedCosts.create("Example Telecom extra", Scope.PRIVATE, eur("13.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                ENERGY_IBAN, null);

        assertThat(jdbc.sql("select transaction_id from fixed_cost_match where fixed_cost_id = ? and month = '2026-02'").param(exact.id())
                .query(Long.class).single()).isEqualTo(near);
        assertThat(jdbc.sql("select transaction_id from fixed_cost_match where fixed_cost_id = ? and month = '2026-02'").param(other.id())
                .query(Long.class).single()).isEqualTo(far);
        assertThat(fixedCosts.matchPayments()).isZero();
    }

    @Test
    void aPausedOrEndedFixedCostIsNotBackFilled() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2026-02-15", -1234, "REF-FEB");
        FixedCost paused = telecomCost(Rhythm.MONTHLY, "2026-01-15");
        jdbc.sql("delete from fixed_cost_match").update();
        fixedCosts.pause(paused.id());
        assertThat(fixedCosts.matchPayments()).isZero();
        fixedCosts.resume(paused.id());
        jdbc.sql("delete from fixed_cost_match").update();
        fixedCosts.end(paused.id(), date("2026-06-01"));

        assertThat(fixedCosts.matchPayments()).isZero();
        assertThat(links()).isZero();
    }

    @Test
    void backFillingTwiceAddsNothingAndANewImportOfOlderRowsLinksThosePastMonths() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2026-05-15", -1234, "REF-MAY");
        telecomCost(Rhythm.MONTHLY, "2026-01-15");
        assertThat(fixedCosts.matchPayments()).isZero();

        telecom(account, "2026-01-14", -1234, "REF-OLD-JAN");
        telecom(account, "2026-03-15", -1234, "REF-OLD-MAR");

        assertThat(fixedCosts.matchPayments()).isEqualTo(2);
        assertThat(linkedMonths()).containsExactly("2026-01", "2026-03", "2026-05");
        assertThat(fixedCosts.matchPayments()).isZero();
    }

    @Test
    void movingTheFirstChargeEarlierBackFillsAndANewAmountKeepsTheLinksOfEarlierMonths() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2026-01-15", -1234, "REF-JAN");
        telecom(account, "2026-02-15", -1234, "REF-FEB");
        telecom(account, "2026-03-15", -1234, "REF-MAR");
        telecom(account, "2026-06-15", -1234, "REF-JUN");
        FixedCost cost = telecomCost(Rhythm.MONTHLY, "2026-04-15");
        assertThat(linkedMonths()).containsExactly("2026-06");

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), cost.amount(), cost.rhythm(), date("2026-01-15"), null, ENERGY_IBAN, null);
        assertThat(linkedMonths()).containsExactly("2026-01", "2026-02", "2026-03", "2026-06");

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), eur("50.00"), cost.rhythm(), date("2026-01-15"), null, ENERGY_IBAN, null);
        assertThat(linkedMonths()).as("this month's link no longer fits, the earlier ones stay").containsExactly("2026-01", "2026-02", "2026-03");
    }

    @Test
    void theFlagsTheMonthsAndTheSummaryAreTheSameWithAndWithoutTheBackFilledLinks() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        telecom(account, "2026-01-15", -1234, "REF-JAN");
        telecom(account, "2026-02-15", -1234, "REF-FEB");
        telecom(account, "2026-03-15", -1234, "REF-MAR");
        telecom(account, "2026-05-15", -1234, "REF-MAY");
        telecomCost(Rhythm.MONTHLY, "2026-01-15");
        assertThat(linkedMonths()).hasSize(4);
        var flags = fixedCosts.flags();
        var months = fixedCosts.months(Scope.PRIVATE);
        var summary = fixedCosts.summary(Scope.PRIVATE);

        jdbc.sql("delete from fixed_cost_match where month < '2026-05'").update();

        assertThat(fixedCosts.flags()).isEqualTo(flags);
        assertThat(fixedCosts.months(Scope.PRIVATE)).isEqualTo(months);
        assertThat(fixedCosts.summary(Scope.PRIVATE)).isEqualTo(summary);
    }

    // ----- earlier links that no longer fit after a change of counterparty, account or scope (issue #184). Today is 2026-06-12.

    private static final String TELECOM_IBAN = "NL80SHOP0000000102";

    private long paidTelecom(Account account, String day, String reference) {
        return pay(account, day, -10000, TransactionStatus.BOOKED, "Example Telecom", TELECOM_IBAN, reference);
    }

    private FixedCost update(FixedCost cost, Scope scope, String name, String iban, Long accountId) {
        return fixedCosts.update(cost.id(), cost.name(), scope, cost.amount(), cost.rhythm(), cost.firstDue(), name, iban, accountId);
    }

    private List<Long> linkedTransactions() {
        return jdbc.sql("select transaction_id from fixed_cost_match order by month").query(Long.class).list();
    }

    @Test
    void changingTheIbanDropsTheEarlierLinksThatNoLongerFitBackFillsThemAndFreesTheOldPayments() {
        Account account = everyday();
        FixedCost cost = energy();
        long energyJan = paidEnergy(account, "2026-01-15", -10000, "E-JAN");
        long energyFeb = paidEnergy(account, "2026-02-15", -10000, "E-FEB");
        long telecomJan = paidTelecom(account, "2026-01-16", "T-JAN");
        long telecomFeb = paidTelecom(account, "2026-02-16", "T-FEB");
        fixedCosts.matchPayments();
        assertThat(linkedTransactions()).containsExactly(energyJan, energyFeb);

        update(cost, cost.scope(), cost.counterpartyName(), TELECOM_IBAN, null);

        assertThat(linkedTransactions()).as("the earlier months are linked again under the new terms").containsExactly(telecomJan, telecomFeb);
        assertThat(fixedCosts.matchOf(energyJan)).isEmpty();
        FixedCost second = fixedCosts.create("Example Energy again", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                ENERGY_IBAN, null);
        assertThat(fixedCosts.matchOf(energyJan)).hasValueSatisfying(match -> assertThat(match.fixedCostId()).isEqualTo(second.id()));
        assertThat(fixedCosts.matchPayments()).isZero();
    }

    @Test
    void anEarlierLinkThatStillFitsKeepsItsRowAndItsMomentWhenAnotherFieldChanges() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "E-JAN");
        fixedCosts.matchPayments();
        jdbc.sql("update fixed_cost_match set matched_at = '2026-02-01T00:00:00Z'").update();

        update(cost, cost.scope(), "Example Energy renamed", ENERGY_IBAN, null);

        assertThat(jdbc.sql("select matched_at from fixed_cost_match").query(String.class).single()).isEqualTo("2026-02-01T00:00:00Z");
    }

    @Test
    void changingTheNameOfACostWithoutAnIbanDropsEarlierLinksToOtherNamesAndKeepsThoseWhoseCleanNameFits() {
        Account account = everyday();
        clock.set(date("2026-06-12"));
        FixedCost cost = fixedCosts.create("Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), "Example Energy", null,
                null);
        long jan = pay(account, "2026-01-15", -10000, TransactionStatus.BOOKED, "Example Energy", null, "N-JAN");
        long feb = pay(account, "2026-02-15", -10000, TransactionStatus.BOOKED, "EX ENERGY 123", null, "N-FEB");
        clean(feb, "Example Energy", null, 1);
        fixedCosts.matchPayments();
        assertThat(linkedTransactions()).containsExactly(jan, feb);
        clean(feb, "Example Telecom", null, 1);

        update(cost, cost.scope(), "Example Telecom", null, null);

        assertThat(linkedTransactions()).as("January is another counterparty now, February's clean name is the new one").containsExactly(feb);
    }

    @Test
    void settingTheAccountDropsEarlierLinksOnOtherAccountsAndKeepsThoseOnTheAccount() {
        Account everyday = everyday();
        Account second = accounts.addManual("Second", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        FixedCost cost = energy();
        paidEnergy(everyday, "2026-01-15", -10000, "A-JAN");
        long feb = paidEnergy(second, "2026-02-15", -10000, "A-FEB");
        fixedCosts.matchPayments();
        assertThat(links()).isEqualTo(2);

        update(cost, cost.scope(), cost.counterpartyName(), cost.counterpartyIban(), second.id());

        assertThat(linkedTransactions()).containsExactly(feb);
    }

    @Test
    void changingTheScopeDropsEarlierLinksToTheOldScopesAccountsAndArchivedAccountsOfTheNewScopeStillFit() {
        Account everyday = everyday();
        Account business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
        FixedCost cost = energy();
        long privateJan = paidEnergy(everyday, "2026-01-15", -10000, "S-PRIVATE");
        long businessFeb = paidEnergy(business, "2026-02-15", -10000, "S-BUSINESS");
        fixedCosts.matchPayments();
        assertThat(linkedTransactions()).containsExactly(privateJan);
        accounts.archive(business.id());

        FixedCost moved = update(cost, Scope.BUSINESS, cost.counterpartyName(), cost.counterpartyIban(), null);

        assertThat(linkedTransactions()).as("the private payment is free, the archived business account's one is linked").containsExactly(businessFeb);
        assertThat(fixedCosts.matchOf(privateJan)).isEmpty();
        update(moved, Scope.BUSINESS, "Example Energy renamed", ENERGY_IBAN, null);
        assertThat(linkedTransactions()).as("it still fits after the account was archived").containsExactly(businessFeb);
    }

    @Test
    void aLinkOfAMonthTheOwnerUntickedStaysAndNoTickOrSkipOrKeptPriceIsTouched() {
        Account account = everyday();
        FixedCost cost = energy();
        long jan = paidEnergy(account, "2026-01-15", -10000, "U-JAN");
        long feb = paidEnergy(account, "2026-02-15", -10000, "U-FEB");
        paidTelecom(account, "2026-01-16", "U-T-JAN");
        fixedCosts.matchPayments();
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-01', '2026-03-01T00:00:00Z')")
                .param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-02', '2026-03-01T00:00:00Z')")
                .param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, '2026-03', '2026-03-01T00:00:00Z')")
                .param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_price_kept (fixed_cost_id, transaction_id, kept_at, amount_cents) values (?, ?, '2026-03-01T00:00:00Z', 10000)")
                .params(cost.id(), feb).update();
        var ticks = fixedCosts.ticks();
        var unticks = fixedCosts.unticks();
        var skips = fixedCosts.skips();

        update(cost, cost.scope(), cost.counterpartyName(), TELECOM_IBAN, null);

        assertThat(linkedTransactions()).as("January keeps the unticked link, February's was dropped and is not linked again")
                .containsExactly(jan);
        assertThat(fixedCosts.ticks()).isEqualTo(ticks).hasSize(1);
        assertThat(fixedCosts.unticks()).isEqualTo(unticks).hasSize(1);
        assertThat(fixedCosts.skips()).isEqualTo(skips).hasSize(1);
        assertThat(jdbc.sql("select count(*) from fixed_cost_price_kept where fixed_cost_id = ? and transaction_id = ?")
                .params(cost.id(), feb).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void changingOnlyTheAmountLeavesEveryEarlierLinkAlone() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "K-JAN");
        paidEnergy(account, "2026-02-15", -10000, "K-FEB");
        fixedCosts.matchPayments();

        fixedCosts.update(cost.id(), cost.name(), cost.scope(), eur("50.00"), cost.rhythm(), cost.firstDue(), cost.counterpartyName(),
                cost.counterpartyIban(), null);

        assertThat(linkedMonths()).containsExactly("2026-01", "2026-02");
    }

    // ----- links after the end date when a fixed cost is ended (issue #484)

    @Test
    void endingAFixedCostDropsTheLinksMadeByMatchingAfterTheEndDateAndFreesTheirPayments() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-03-15", -10000, "E-MAR");
        long apr = paidEnergy(account, "2026-04-15", -10000, "E-APR");
        paidEnergy(account, "2026-05-15", -10000, "E-MAY");
        fixedCosts.matchPayments();
        assertThat(linkedMonths()).containsExactly("2026-03", "2026-04", "2026-05");

        fixedCosts.end(cost.id(), date("2026-03-31"));

        assertThat(linkedMonths()).containsExactly("2026-03");
        assertThat(fixedCosts.matchOf(apr)).isEmpty();
        assertThat(fixedCosts.matchPayments()).as("an ended fixed cost is not matched again").isZero();
    }

    @Test
    void aLinkSetByHandAndOneOfAnUntickedMonthStayWhenTheFixedCostEnds() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-04-15", -10000, "H-APR");
        paidEnergy(account, "2026-05-15", -10000, "H-MAY");
        long june = paidEnergy(account, "2026-06-12", -9000, "H-JUN");
        fixedCosts.matchPayments();
        fixedCosts.choosePayment(cost.id(), june);
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-05', '2026-06-01T00:00:00Z')")
                .param(cost.id()).update();
        assertThat(linkedMonths()).containsExactly("2026-04", "2026-05", "2026-06");

        fixedCosts.end(cost.id(), date("2026-03-31"));

        assertThat(linkedMonths()).as("April was matched and goes; May was unticked and June was chosen by hand").containsExactly("2026-05", "2026-06");
        assertThat(fixedCosts.matchOf(june)).isPresent();
    }

    @Test
    void endingOnADayInTheMonthKeepsTheLinkOfAChargeBeforeItAndDropsOneAfterIt() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-05-15", -10000, "D-MAY");
        paidEnergy(account, "2026-06-15", -10000, "D-JUN");
        fixedCosts.matchPayments();

        fixedCosts.end(cost.id(), date("2026-06-14"));

        assertThat(linkedMonths()).containsExactly("2026-05");
    }

    @Test
    void endingTodayDropsTheLinkOfAChargeStillAheadAndResumingLinksItAgain() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-05-15", -10000, "T-MAY");
        paidEnergy(account, "2026-06-15", -10000, "T-JUN");
        fixedCosts.matchPayments();

        fixedCosts.end(cost.id(), null);
        assertThat(linkedMonths()).as("today is 12 June: the charge of the 15th is after it").containsExactly("2026-05");

        clock.set(date("2026-07-01"));
        fixedCosts.resume(cost.id());

        assertThat(linkedMonths()).as("matching links the dropped month again").containsExactly("2026-05", "2026-06");
    }

    @Test
    void pausingDropsNoLink() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-05-15", -10000, "P-MAY");
        fixedCosts.matchPayments();

        fixedCosts.pause(cost.id());

        assertThat(linkedMonths()).containsExactly("2026-05");
    }

    // ----- earlier links in a month without a charge after a change of rhythm or first charge (issue #375)

    private FixedCost reschedule(FixedCost cost, Rhythm rhythm, String firstDue) {
        return fixedCosts.update(cost.id(), cost.name(), cost.scope(), cost.amount(), rhythm, date(firstDue), cost.counterpartyName(),
                cost.counterpartyIban(), null);
    }

    @Test
    void changingToQuarterlyDropsTheLinksOfMonthsOffTheRhythmAndFreesTheirPayments() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "Q-JAN");
        long feb = paidEnergy(account, "2026-02-15", -10000, "Q-FEB");
        fixedCosts.matchPayments();
        assertThat(linkedMonths()).containsExactly("2026-01", "2026-02");

        reschedule(cost, Rhythm.QUARTERLY, "2026-01-15");

        assertThat(linkedMonths()).containsExactly("2026-01");
        assertThat(fixedCosts.matchOf(feb)).isEmpty();
        FixedCost second = fixedCosts.create("Example Energy again", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null,
                ENERGY_IBAN, null);
        assertThat(fixedCosts.matchOf(feb)).hasValueSatisfying(match -> assertThat(match.fixedCostId()).isEqualTo(second.id()));
        assertThat(fixedCosts.matchPayments()).isZero();
    }

    @Test
    void movingTheFirstChargeLaterDropsTheLinksBeforeItsMonthAndKeepsThatMonth() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "L-JAN");
        paidEnergy(account, "2026-02-15", -10000, "L-FEB");
        paidEnergy(account, "2026-03-15", -10000, "L-MAR");
        fixedCosts.matchPayments();
        assertThat(linkedMonths()).containsExactly("2026-01", "2026-02", "2026-03");

        reschedule(cost, cost.rhythm(), "2026-03-15");

        assertThat(linkedMonths()).containsExactly("2026-03");
    }

    @Test
    void movingTheFirstChargeLaterInTheSameMonthOrToAnEarlierDayKeepsEveryEarlierLink() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "W-JAN");
        paidEnergy(account, "2026-02-15", -10000, "W-FEB");
        fixedCosts.matchPayments();

        FixedCost later = reschedule(cost, cost.rhythm(), "2026-01-25");
        assertThat(linkedMonths()).as("the window is not checked again").containsExactly("2026-01", "2026-02");
        reschedule(later, later.rhythm(), "2026-01-01");
        assertThat(linkedMonths()).containsExactly("2026-01", "2026-02");
    }

    @Test
    void aLinkOfAnUntickedMonthStaysAndNoTickSkipOrKeptPriceIsTouchedAfterARhythmChange() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "R-JAN");
        long feb = paidEnergy(account, "2026-02-15", -10000, "R-FEB");
        paidEnergy(account, "2026-03-15", -10000, "R-MAR");
        fixedCosts.matchPayments();
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, '2026-02', '2026-03-01T00:00:00Z')")
                .param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, '2026-03', '2026-04-01T00:00:00Z')")
                .param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, '2026-05', '2026-06-01T00:00:00Z')")
                .param(cost.id()).update();
        jdbc.sql("insert into fixed_cost_price_kept (fixed_cost_id, transaction_id, kept_at, amount_cents) values (?, ?, '2026-03-01T00:00:00Z', 10000)")
                .params(cost.id(), feb).update();
        var ticks = fixedCosts.ticks();
        var unticks = fixedCosts.unticks();
        var skips = fixedCosts.skips();

        reschedule(cost, Rhythm.QUARTERLY, "2026-01-15");

        assertThat(linkedMonths()).as("March is off the rhythm and goes, unticked February stays").containsExactly("2026-01", "2026-02");
        assertThat(fixedCosts.ticks()).isEqualTo(ticks).hasSize(1);
        assertThat(fixedCosts.unticks()).isEqualTo(unticks).hasSize(1);
        assertThat(fixedCosts.skips()).isEqualTo(skips).hasSize(1);
        assertThat(jdbc.sql("select count(*) from fixed_cost_price_kept").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void anEarlierLinkInAMonthWithAChargeKeepsItsRowAndItsMomentAfterARhythmChange() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-01-15", -10000, "M-JAN");
        paidEnergy(account, "2026-02-15", -10000, "M-FEB");
        fixedCosts.matchPayments();
        jdbc.sql("update fixed_cost_match set matched_at = '2026-02-01T00:00:00Z'").update();

        reschedule(cost, Rhythm.QUARTERLY, "2026-01-15");

        assertThat(jdbc.sql("select month, matched_at from fixed_cost_match").query((rs, n) -> rs.getString(1) + " " + rs.getString(2)).list())
                .containsExactly("2026-01 2026-02-01T00:00:00Z");
    }

    // ----- a booked charge that was never matched counts the month as paid (issue #384)

    /** Example Energy, 100.00 on the 15th, today 20 June, with the IBAN that matches {@link #ENERGY_IBAN}. */
    private FixedCost lateEnergy() {
        FixedCost cost = energy();
        clock.set(date("2026-06-20"));
        return cost;
    }

    private int rowsInEveryTable() {
        return jdbc.sql("select (select count(*) from fixed_cost_match) + (select count(*) from fixed_cost_paid) "
                + "+ (select count(*) from fixed_cost_unpaid) + (select count(*) from fixed_cost_skipped) "
                + "+ (select count(*) from fixed_cost_price_kept) + (select count(*) from transactions)").query(Integer.class).single();
    }

    @Test
    void aBookedChargeOfAnotherPriceThatWasNeverMatchedMarksTheMonthPaidWithoutALink() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        long charge = paidEnergy(account, "2026-06-16", -13000, "REF-1");
        int before = rowsInEveryTable();

        FixedCostMonth month = fixedCosts.month(cost.id());

        assertThat(month.status()).isEqualTo(Status.PAID);
        assertThat(month.payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(charge));
        assertThat(month.overdue()).isFalse();
        assertThat(month.byHand()).isFalse();
        assertThat(month.isPaidByMatch()).isTrue();
        assertThat(links()).isZero();
        assertThat(fixedCosts.months(Scope.PRIVATE)).singleElement().satisfies(m -> assertThat(m.status()).isEqualTo(Status.PAID));
        assertThat(fixedCosts.summary(Scope.PRIVATE).hasStillToCome()).isFalse();
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).isEmpty();
        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-20"), date("2026-06-30"))).isEmpty();
        assertThat(fixedCosts.committed()).isEmpty();
        assertThat(rowsInEveryTable()).as("reading writes nothing").isEqualTo(before);
    }

    @Test
    void theChargeLeavesTheStillToComeTotalLowerByTheFixedCostsAmount() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).hasSize(1);
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToComeTotal()).isEqualTo(eur("100.00"));

        paidEnergy(account, "2026-06-16", -13000, "REF-1");

        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToComeTotal()).isEqualTo(eur("0.00"));
        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @Test
    void thePriceChangeFlagStillAsksAndKeepingItLeavesTheMonthPaidByThatCharge() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        long charge = paidEnergy(account, "2026-06-16", -13000, "REF-1");

        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> assertThat(flag.isPriceChange()).isTrue());

        fixedCosts.keepAmount(cost.id(), charge);

        assertThat(fixedCosts.flags()).isEmpty();
        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.month(cost.id()).payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(charge));
        assertThat(links()).isZero();
    }

    @Test
    void takingOverThePriceLinksTheArrivedChargeAndTheMonthIsPaidByAMatchOfTheSameTransaction() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        long charge = paidEnergy(account, "2026-06-16", -13000, "REF-1");

        fixedCosts.takeOverAmount(cost.id(), charge);

        assertThat(fixedCosts.flags()).isEmpty();
        assertThat(links()).isEqualTo(1);
        assertThat(fixedCosts.matchOf(charge)).isPresent();
        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.month(cost.id()).payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(charge));
    }

    @ParameterizedTest(name = "booked {0}: {1}")
    @CsvSource({"2026-06-07,false", "2026-06-08,true", "2026-06-22,true", "2026-06-23,false"})
    void anArrivedChargeCountsOnlyWithinSevenDaysOfTheExpectedDateBothEndsIncluded(String booked, boolean paid) {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, booked, -13000, "REF-1");
        clock.set(date("2026-06-23"));

        assertThat(status(cost)).isEqualTo(paid ? Status.PAID : Status.STILL_TO_COME);
    }

    @Test
    void nextMonthsOccurrenceIsPaidByAChargeOnlyOnceItsWindowHasBegun() {
        Account account = everyday();
        clock.set(date("2026-06-28"));
        fixedCosts.create("Example Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-02"), "Example Energy", ENERGY_IBAN,
                null);
        paidEnergy(account, "2026-06-27", -13000, "REF-1");

        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-28"), date("2026-07-31")))
                .as("window of 2 July began on 25 June: its charge has arrived").extracting(m -> m.expected().orElseThrow())
                .doesNotContain(date("2026-07-02"));

        clock.set(date("2026-06-24"));
        assertThat(fixedCosts.chargesToCome(Scope.PRIVATE, date("2026-06-24"), date("2026-07-31")))
                .as("on 24 June the window has not begun").extracting(m -> m.expected().orElseThrow()).contains(date("2026-07-02"));
    }

    @Test
    void aChargeAlreadyLinkedToAnotherFixedCostWithTheSameIbanDoesNotMarkThisOne() {
        Account account = everyday();
        FixedCost first = lateEnergy();
        FixedCost second = fixedCosts.create("Example Energy second", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Energy", ENERGY_IBAN, null);
        paidEnergy(account, "2026-06-16", -10000, "REF-1");

        fixedCosts.matchPayments();

        assertThat(links()).isEqualTo(1);
        assertThat(List.of(status(first), status(second))).containsExactlyInAnyOrder(Status.PAID, Status.STILL_TO_COME);
    }

    @Test
    void aPendingAnIncomingAnotherAccountAndTheBookkeepingAccountLeaveTheMonthStillToCome() {
        Account account = everyday();
        Account other = accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002");
        Account bookkeeping = accounts.addManual("Bookkeeping", Scope.PRIVATE, Kind.CURRENT, "NL94XMPL0000000003");
        jdbc.sql("update account set source = 'bookkeeping' where id = ?").param(bookkeeping.id()).update();
        clock.set(date("2026-06-12"));
        FixedCost cost = fixedCosts.create("Example Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"),
                "Example Energy", ENERGY_IBAN, account.id());
        clock.set(date("2026-06-20"));

        pay(account, "2026-06-16", -13000, TransactionStatus.PENDING, "Example Energy", ENERGY_IBAN, "REF-PENDING");
        assertThat(status(cost)).as("pending").isEqualTo(Status.STILL_TO_COME);
        pay(account, "2026-06-16", 13000, TransactionStatus.BOOKED, "Example Energy", ENERGY_IBAN, "REF-IN");
        assertThat(status(cost)).as("incoming").isEqualTo(Status.STILL_TO_COME);
        paidEnergy(other, "2026-06-16", -13000, "REF-OTHER");
        assertThat(status(cost)).as("another account than its own").isEqualTo(Status.STILL_TO_COME);
        paidEnergy(bookkeeping, "2026-06-16", -13000, "REF-BOOKKEEPING");
        assertThat(status(cost)).as("bookkeeping account").isEqualTo(Status.STILL_TO_COME);
    }

    @Test
    void aTickAndASkipWinOverAnArrivedCharge() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        paidEnergy(account, "2026-06-16", -13000, "REF-1");
        assertThat(status(cost)).isEqualTo(Status.PAID);

        fixedCosts.tick(cost.id());
        assertThat(fixedCosts.month(cost.id()).byHand()).as("a tick wins").isTrue();

        jdbc.sql("delete from fixed_cost_paid").update();
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, '2026-06', '2026-06-20T08:00:00Z')")
                .param(cost.id()).update();
        assertThat(status(cost)).as("a skip wins").isEqualTo(Status.SKIPPED);
    }

    @Test
    void anUntickOfAMonthPaidByAnArrivedChargeKeepsItStillToComeAndOverdueEvenAfterMatchingRunsAgain() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        paidEnergy(account, "2026-06-16", -13000, "REF-1");
        assertThat(status(cost)).isEqualTo(Status.PAID);

        fixedCosts.untick(cost.id());

        assertThat(fixedCosts.month(cost.id()).status()).isEqualTo(Status.STILL_TO_COME);
        assertThat(fixedCosts.month(cost.id()).overdue()).isTrue();
        fixedCosts.matchPayments();
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);
        assertThat(links()).isZero();
    }

    @Test
    void aSkipOfAMonthPaidByAnArrivedChargeIsRefused() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        paidEnergy(account, "2026-06-16", -13000, "REF-1");

        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.skip(cost.id(), java.time.YearMonth.of(2026, 6)));
    }

    @Test
    void aFixedCostWithoutACounterpartyStaysByHandAndOverdue() {
        Account account = everyday();
        clock.set(date("2026-06-20"));
        FixedCost cost = fixedCosts.create("Energy by hand", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), null, null, null);
        paidEnergy(account, "2026-06-16", -13000, "REF-1");

        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);
        assertThat(fixedCosts.month(cost.id()).overdue()).isTrue();
    }

    @Test
    void theNewestOfSeveralArrivedChargesIsTheOneShown() {
        Account account = everyday();
        FixedCost cost = lateEnergy();
        paidEnergy(account, "2026-06-14", -13000, "REF-OLD");
        long newest = paidEnergy(account, "2026-06-17", -14000, "REF-NEW");

        assertThat(fixedCosts.month(cost.id()).payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(newest));
    }

    // ----- tolerance edges and price change

    private FixedCost gym() {
        clock.set(date("2026-06-16"));
        return fixedCosts.create("Example Gym", Scope.PRIVATE, eur("10.00"), Rhythm.MONTHLY, date("2026-01-15"), "Example Gym",
                "NL53SHOP0000000103", null);
    }

    private long paidGym(Account account, long cents, String reference) {
        return pay(account, "2026-06-15", cents, TransactionStatus.BOOKED, "Example Gym", "NL53SHOP0000000103", reference);
    }

    @ParameterizedTest
    @CsvSource({"-1100", "-900"})
    void aChargeWithinATenthIsMatchedAndNotFlagged(long cents) {
        Account account = everyday();
        FixedCost cost = gym();
        paidGym(account, cents, "REF-1");

        fixedCosts.matchPayments();

        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.flags()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"-1101, 11.01", "-899, 8.99"})
    void aChargeBeyondATenthIsNotMatchedAndFlagsAPriceChange(long cents, String shown) {
        Account account = everyday();
        FixedCost cost = gym();
        paidGym(account, cents, "REF-1");

        fixedCosts.matchPayments();

        assertThat(links()).isZero();
        assertThat(status(cost)).as("paid by the arrived charge, not linked (issue #384)").isEqualTo(Status.PAID);
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> {
            assertThat(flag.isPriceChange()).isTrue();
            assertThat(flag.charged()).contains(eur(shown));
        });
    }

    @Test
    void takingOverTheNewPriceChangesTheAmountClearsTheFlagAndLinksTheCharge() {
        Account account = everyday();
        FixedCost cost = gym();
        long charge = paidGym(account, -1101, "REF-1");

        fixedCosts.takeOverAmount(cost.id(), charge);

        assertThat(fixedCosts.get(cost.id()).amount()).isEqualTo(eur("11.01"));
        assertThat(fixedCosts.flags()).isEmpty();
        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.month(cost.id()).payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(charge));
    }

    @Test
    void keepingTheAmountClearsTheFlagButALaterChargeThatDiffersRaisesItAgain() {
        Account account = everyday();
        FixedCost cost = gym();
        long charge = paidGym(account, -1101, "REF-1");

        fixedCosts.keepAmount(cost.id(), charge);

        assertThat(fixedCosts.get(cost.id()).amount()).isEqualTo(eur("10.00"));
        assertThat(fixedCosts.flags()).isEmpty();

        clock.set(date("2026-07-16"));
        pay(account, "2026-07-15", -1101, TransactionStatus.BOOKED, "Example Gym", "NL53SHOP0000000103", "REF-2");
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> assertThat(flag.isPriceChange()).isTrue());
    }

    @Test
    void aBankCorrectionOfAKeptChargeBeyondTheToleranceRaisesThePriceChangeAgain() {
        Account account = everyday();
        FixedCost cost = gym();
        long charge = paidGym(account, -1101, "REF-1");
        fixedCosts.keepAmount(cost.id(), charge);
        assertThat(fixedCosts.flags()).isEmpty();

        paidGym(account, -1101, "REF-1");
        assertThat(fixedCosts.flags()).as("the same amount stays kept").isEmpty();

        paidGym(account, -1500, "REF-1");
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> {
            assertThat(flag.isPriceChange()).isTrue();
            assertThat(flag.charged()).contains(eur("15.00"));
        });
    }

    @Test
    void thePriceChangeFlagCarriesTheBookingDateOfTheCharge() {
        Account account = everyday();
        FixedCost cost = gym();
        paidGym(account, -1101, "REF-1");

        assertThat(fixedCosts.flags(cost.id())).singleElement().satisfies(flag -> assertThat(flag.booked()).contains(date("2026-06-15")));
    }

    @Test
    void takeOverAndKeepAreRefusedUnlessTheTransactionIsTheCurrentFlag() {
        Account account = everyday();
        FixedCost cost = gym();
        long charge = paidGym(account, -1101, "REF-1");
        long other = pay(account, "2026-06-01", -5000, TransactionStatus.BOOKED, "Corner Grocery", "NL80SHOP0000000102", "REF-2");
        FixedCost quiet = add("Example Telecom", Scope.PRIVATE, "20.00", Rhythm.MONTHLY, "2026-01-15");

        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.takeOverAmount(cost.id(), other));
        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.keepAmount(cost.id(), other));
        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.takeOverAmount(quiet.id(), charge));
        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.keepAmount(quiet.id(), charge));
        refuse(Reason.NOT_FOUND, () -> fixedCosts.keepAmount(4711, charge));

        assertThat(fixedCosts.get(cost.id()).amount()).isEqualTo(eur("10.00"));
        assertThat(jdbc.sql("select count(*) from fixed_cost_price_kept").query(Integer.class).single()).isZero();
    }

    @Test
    void twoFixedCostsOfOneCounterpartyAtDifferentAmountsBothChargedAreNotFlagged() {
        Account account = everyday();
        clock.set(date("2026-06-16"));
        fixedCosts.create("Example Energy base", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-01-15"), null, ENERGY_IBAN, null);
        fixedCosts.create("Example Energy extra", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, date("2026-01-15"), null, ENERGY_IBAN, null);
        paidEnergy(account, "2026-06-15", -2000, "REF-1");
        paidEnergy(account, "2026-06-15", -3000, "REF-2");

        fixedCosts.matchPayments();

        assertThat(links()).isEqualTo(2);
        assertThat(fixedCosts.flags()).isEmpty();
    }

    // ----- missing charges

    private long deliveredOn(Account account, String day) {
        clock.set(date(day));
        return pay(account, day, -500, TransactionStatus.BOOKED, "Corner Grocery", null, "GROCERY-" + day);
    }

    private FixedCost dueOnTheFirst() {
        clock.set(date("2026-06-01"));
        return fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-06-01"), "Example Telecom",
                "NL53SHOP0000000103", null);
    }

    @Test
    void aChargeIsMissingOnlyAfterItsWindowClosedAndTransactionsWereDeliveredAfterwards() {
        Account account = everyday();
        dueOnTheFirst();

        deliveredOn(account, "2026-06-08");
        assertThat(fixedCosts.flags()).as("the window (1 June + 7 days) is still open on the 8th").isEmpty();

        clock.set(date("2026-06-09"));
        assertThat(fixedCosts.flags()).as("the last delivery was on the 8th, not after the window").isEmpty();

        deliveredOn(account, "2026-06-09");
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> {
            assertThat(flag.isMissing()).isTrue();
            assertThat(flag.month()).isEqualTo(java.time.YearMonth.of(2026, 6));
            assertThat(flag.expected()).isEqualTo(date("2026-06-01"));
        });
    }

    @Test
    void anImportOfOldTransactionsAfterTheWindowRaisesNoMissingFlagButALaterBookedOneDoes() {
        Account account = everyday();
        dueOnTheFirst();
        clock.set(date("2026-06-12"));
        pay(account, "2026-06-05", -500, TransactionStatus.BOOKED, "Corner Grocery", null, "OLD-1");
        assertThat(fixedCosts.flags()).as("delivered after the window, but booked before it closed").isEmpty();

        pay(account, "2026-06-09", -500, TransactionStatus.BOOKED, "Corner Grocery", null, "NEW-1");
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> assertThat(flag.isMissing()).isTrue());
    }

    @Test
    void aChargeIsNotMissingWhenItWasTickedSkippedLinkedOrHasNoCounterpartyOrDoesNotRun() {
        Account account = everyday();
        FixedCost ticked = dueOnTheFirst();
        FixedCost skipped = fixedCosts.create("Skipped", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-06-01"), "Skipped Shop",
                null, null);
        FixedCost linked = fixedCosts.create("Linked", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-06-01"), null, ENERGY_IBAN,
                null);
        fixedCosts.create("By hand", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-06-01"), null, null, null);
        FixedCost paused = fixedCosts.create("Paused", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-06-01"), "Paused Shop", null,
                null);
        FixedCost endedToday = fixedCosts.create("Ended", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-06-01"), "Ended Shop",
                null, null);
        fixedCosts.tick(ticked.id());
        fixedCosts.skip(skipped.id(), java.time.YearMonth.of(2026, 6));
        paidEnergy(account, "2026-06-02", -2000, "REF-1");
        fixedCosts.matchPayments();
        fixedCosts.pause(paused.id());

        clock.set(date("2026-06-09"));
        deliveredOn(account, "2026-06-09");
        fixedCosts.end(endedToday.id(), null);

        assertThat(status(linked)).isEqualTo(Status.PAID);
        assertThat(fixedCosts.flags()).isEmpty();
    }

    @Test
    void aWindowThatClosedBeforeThePreviousMonthIsNotFlagged() {
        Account account = everyday();
        clock.set(date("2026-06-01"));
        fixedCosts.create("Example Insurance", Scope.PRIVATE, eur("60.00"), Rhythm.QUARTERLY, date("2026-06-01"), "Example Insurance",
                "NL53SHOP0000000103", null);

        deliveredOn(account, "2026-08-20");

        assertThat(fixedCosts.flags()).as("the June window closed two months ago and nothing is due in July or August").isEmpty();
    }

    @Test
    void aChargeAtAnotherPriceIsAPriceChangeAndNotAMissingCharge() {
        Account account = everyday();
        FixedCost cost = dueOnTheFirst();
        clock.set(date("2026-07-09"));
        pay(account, "2026-07-02", -3000, TransactionStatus.BOOKED, "Example Telecom", "NL53SHOP0000000103", "REF-1");
        deliveredOn(account, "2026-07-09");

        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> {
            assertThat(flag.isPriceChange()).isTrue();
            assertThat(flag.charged()).contains(eur("30.00"));
            assertThat(flag.cost().id()).isEqualTo(cost.id());
        });
    }

    @Test
    void anUntickedMatchedMonthWhoseWindowClosedIsFlaggedAsMissing() {
        Account account = everyday();
        FixedCost cost = energy();
        paidEnergy(account, "2026-06-15", -10000, "REF-1");
        fixedCosts.matchPayments();
        fixedCosts.untick(cost.id());

        deliveredOn(account, "2026-06-23");

        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> assertThat(flag.isMissing()).isTrue());
    }

    @Test
    void markingAMissingChargeAsPaidTicksThatMonthEvenInThePreviousMonthAndOtherMonthsAreRefused() {
        Account account = everyday();
        clock.set(date("2026-05-01"));
        FixedCost cost = fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-05-01"),
                "Example Telecom", null, null);
        deliveredOn(account, "2026-06-03");
        assertThat(fixedCosts.flags()).singleElement().satisfies(flag -> assertThat(flag.month()).isEqualTo(java.time.YearMonth.of(2026, 5)));

        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.markPaid(cost.id(), java.time.YearMonth.of(2026, 6)));
        fixedCosts.markPaid(cost.id(), java.time.YearMonth.of(2026, 5));

        assertThat(fixedCosts.flags()).isEmpty();
        assertThat(jdbc.sql("select month from fixed_cost_paid").query(String.class).list()).containsExactly("2026-05");
    }

    @Test
    void endingAFixedCostFromAMissingFlagEndsItTodayAndTheFlagGoes() {
        Account account = everyday();
        FixedCost cost = dueOnTheFirst();
        deliveredOn(account, "2026-06-09");
        assertThat(fixedCosts.flags()).hasSize(1);

        fixedCosts.end(cost.id(), null);

        assertThat(fixedCosts.flags()).isEmpty();
        assertThat(fixedCosts.get(cost.id()).endedOn()).isEqualTo(date("2026-06-09"));
    }

    // ----- skipping a period

    @Test
    void skippingThisMonthTakesItOutOfStillToComeAndTheTotalsButNotOutOfTheYear() {
        FixedCost cost = add("Example Telecom", Scope.PRIVATE, "20.00", Rhythm.MONTHLY, "2026-06-15");
        FixedCostSummary before = fixedCosts.summary(Scope.PRIVATE);
        assertThat(before.stillToComeTotal()).isEqualTo(eur("20.00"));

        fixedCosts.skip(cost.id(), java.time.YearMonth.of(2026, 6));

        assertThat(status(cost)).isEqualTo(Status.SKIPPED);
        FixedCostSummary after = fixedCosts.summary(Scope.PRIVATE);
        assertThat(after.hasStillToCome()).isFalse();
        assertThat(after.stillToComeTotal()).isEqualTo(Money.zero());
        assertThat(after.perMonth()).isEqualTo(before.perMonth());
        assertThat(after.perYear()).isEqualTo(before.perYear());

        fixedCosts.unskip(cost.id(), java.time.YearMonth.of(2026, 6));
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);
        refuse(Reason.NOT_SKIPPED, () -> fixedCosts.unskip(cost.id(), java.time.YearMonth.of(2026, 6)));
    }

    @Test
    void tickingASkippedMonthDeletesTheSkipAndOnlyThisMonthOrAFlaggedOneCanBeSkipped() {
        FixedCost cost = add("Example Telecom", Scope.PRIVATE, "20.00", Rhythm.MONTHLY, "2026-06-15");
        fixedCosts.skip(cost.id(), java.time.YearMonth.of(2026, 6));

        fixedCosts.tick(cost.id());

        assertThat(status(cost)).isEqualTo(Status.PAID);
        assertThat(jdbc.sql("select count(*) from fixed_cost_skipped").query(Integer.class).single()).isZero();
        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.skip(cost.id(), java.time.YearMonth.of(2026, 6)));
        refuse(Reason.NOT_FLAGGED, () -> fixedCosts.skip(cost.id(), java.time.YearMonth.of(2026, 3)));
    }

    // ----- what the owner entered is never lost (hard rule 10)

    @Test
    void nothingASyncOrMatchingRunsDeletesWhatTheOwnerAnsweredAndRunningTwiceAddsNothing() {
        Account account = everyday();
        FixedCost cost = gym();
        long charge = paidGym(account, -1101, "REF-1");
        fixedCosts.keepAmount(cost.id(), charge);
        FixedCost telecom = add("Example Telecom", Scope.PRIVATE, "20.00", Rhythm.MONTHLY, "2026-06-20");
        fixedCosts.skip(telecom.id(), java.time.YearMonth.of(2026, 6));
        FixedCost energy = fixedCosts.create("Example Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-06-18"), null,
                ENERGY_IBAN, null);
        fixedCosts.tick(energy.id());

        for (int run = 0; run < 2; run++) {
            paidGym(account, -1101, "REF-1");
            fixedCosts.matchPayments();
        }

        assertThat(jdbc.sql("select count(*) from fixed_cost_price_kept").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from fixed_cost_skipped").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from fixed_cost_paid").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transactions").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aHalfYearOfFictionalChargesGivesTheExpectedFlags() {
        Account account = everyday();
        clock.set(date("2026-01-02"));
        fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-01-03"), "Example Telecom",
                "NL80SHOP0000000102", null);
        fixedCosts.create("Example Insurance", Scope.PRIVATE, eur("60.00"), Rhythm.QUARTERLY, date("2026-01-10"), "Example Insurance",
                "NL53SHOP0000000103", null);
        fixedCosts.create("Example Gym", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, date("2026-01-05"), "Example Gym", "NL10SHOP0000000101",
                null);
        fixedCosts.create("Example Energy", Scope.PRIVATE, eur("80.00"), Rhythm.MONTHLY, date("2026-01-12"), "Example Energy", null,
                null);
        for (int month = 1; month <= 6; month++) {
            String m = String.format("2026-%02d", month);
            clock.set(date(m + "-20"));
            pay(account, m + "-03", -2000, TransactionStatus.BOOKED, "Example Telecom", "NL80SHOP0000000102", "T-" + m);
            // the gym raises its price from April
            pay(account, m + "-05", month >= 4 ? -3600 : -3000, TransactionStatus.BOOKED, "Example Gym", "NL10SHOP0000000101", "G-" + m);
            if (month == 1 || month == 4) {
                pay(account, m + "-10", -6000, TransactionStatus.BOOKED, "Example Insurance", "NL53SHOP0000000103", "I-" + m);
            }
            if (month <= 3) {
                pay(account, m + "-12", -8000, TransactionStatus.BOOKED, "Example Energy", null, "E-" + m);
            }
            fixedCosts.matchPayments();
        }
        clock.set(date("2026-06-25"));
        pay(account, "2026-06-24", -500, TransactionStatus.BOOKED, "Corner Grocery", null, "G-final");

        assertThat(fixedCosts.flags()).extracting(f -> f.cost().name() + ":" + f.kind() + ":" + f.month())
                .containsExactlyInAnyOrder("Example Gym:PRICE_CHANGE:2026-06", "Example Energy:MISSING:2026-06");
    }

    // ----- the clean counterparty (issue #112)

    /** Sets the clean layer of a stored transaction, as CleaningService would have written it; a null version means "not derived yet". */
    private void clean(long transactionId, String name, String iban, Integer version) {
        jdbc.sql("update transactions set clean_counterparty = ?, clean_counterparty_iban = ?, clean_version = ? where id = ?")
                .params(name, iban, version, transactionId).update();
    }

    private FixedCost energyByName(String name) {
        clock.set(date("2026-06-12"));
        return fixedCosts.create("Energy", Scope.PRIVATE, eur("100.00"), Rhythm.MONTHLY, date("2026-01-15"), name, null, null);
    }

    private void aChargeDeliveredAsAProcessorIsMatchedByCostNamed(String costName) {
        Account account = everyday();
        long payment = pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, "Example Energy via Example Pay", null, "REF-1");
        clean(payment, "Example Energy", null, CleanText.VERSION);

        // Creating a fixed cost matches at once.
        FixedCost cost = energyByName(costName);

        assertThat(links()).isEqualTo(1);
        assertThat(fixedCosts.month(cost.id()).payment()).hasValueSatisfying(t -> assertThat(t.id()).isEqualTo(payment));
        assertThat(fixedCosts.matchPayments()).isZero();
    }

    @Test
    void aFixedCostWithTheDeliveredNameMatchesAChargeWhoseCleanNameDiffers() {
        aChargeDeliveredAsAProcessorIsMatchedByCostNamed("example  energy VIA Example Pay");
    }

    @Test
    void aFixedCostWithTheCleanNameMatchesAChargeWhoseDeliveredNameDiffers() {
        aChargeDeliveredAsAProcessorIsMatchedByCostNamed("Example Energy");
    }

    @Test
    void aFixedCostWithAnIbanMatchesAChargeWhoseIbanIsOnlyFoundInTheText() {
        Account account = everyday();
        FixedCost cost = energy();
        long payment = pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, null, null, "REF-1");
        clean(payment, "Example Energy", ENERGY_IBAN, CleanText.VERSION);

        assertThat(fixedCosts.matchPayments()).isEqualTo(1);

        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @Test
    void aFixedCostWithTheDeliveredIbanStillMatchesWhenTheCleanIbanIsAnother() {
        Account account = everyday();
        FixedCost cost = energy();
        long payment = paidEnergy(account, "2026-06-15", -10000, "REF-1");
        clean(payment, "Example Energy", "NL80SHOP0000000102", CleanText.VERSION);

        fixedCosts.matchPayments();

        assertThat(status(cost)).isEqualTo(Status.PAID);
    }

    @Test
    void aRowThatIsNotDerivedMatchesOnItsDeliveredFieldsOnlyAndStaleCleanColumnsAreIgnored() {
        Account account = everyday();
        FixedCost cost = energy();
        long payment = pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, "Example Telecom", "NL80SHOP0000000102", "REF-1");
        clean(payment, "Example Energy", ENERGY_IBAN, null);

        assertThat(fixedCosts.matchPayments()).isZero();
        assertThat(status(cost)).isEqualTo(Status.STILL_TO_COME);

        long own = paidEnergy(account, "2026-05-15", -10000, "REF-2");
        clean(own, "Something Else", "NL80SHOP0000000102", null);
        assertThat(fixedCosts.matchPayments()).as("delivered IBAN matches although the stale clean columns say otherwise").isEqualTo(1);
    }

    @Test
    void matchingWithCleanValuesTwiceStoresNothingTwice() {
        Account account = everyday();
        energy();
        long payment = pay(account, "2026-06-15", -10000, TransactionStatus.BOOKED, null, null, "REF-1");
        clean(payment, "Example Energy", ENERGY_IBAN, CleanText.VERSION);

        fixedCosts.matchPayments();
        int links = links();
        assertThat(fixedCosts.matchPayments()).isZero();

        assertThat(links()).isEqualTo(links).isEqualTo(1);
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

    // ----- issue #194: the category of a fixed cost

    private static final long PRIVATE_CATEGORY = 900;
    private static final long BUSINESS_CATEGORY = 901;
    private static final long BOTH_CATEGORY = 902;

    private void categories() {
        jdbc.sql("insert into category (id, name, scope, created_at) values (900, 'Test phone', 'private', '2026-01-01T10:00:00Z'), "
                + "(901, 'Test office', 'business', '2026-01-01T10:00:00Z'), (902, 'Test shared', null, '2026-01-01T10:00:00Z')").update();
    }

    private Long storedCategory(FixedCost cost) {
        return jdbc.sql("select category_id from fixed_cost where id = ?").param(cost.id()).query(Long.class).optional().orElse(null);
    }

    private FixedCost withCategory(Scope scope, Long category) {
        return fixedCosts.create("Example Telecom", scope, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null, category);
    }

    private long fixedCostRows() {
        return jdbc.sql("select count(*) from fixed_cost").query(Long.class).single();
    }

    @Test
    void createAndUpdateStoreTheCategoryAndTheOldSignaturesKeepIt() {
        categories();
        FixedCost created = withCategory(Scope.PRIVATE, PRIVATE_CATEGORY);
        assertThat(created.categoryId()).isEqualTo(PRIVATE_CATEGORY);
        assertThat(storedCategory(created)).isEqualTo(PRIVATE_CATEGORY);

        FixedCost renamed = fixedCosts.update(created.id(), "Example Telecom 2", Scope.PRIVATE, eur("26.00"), Rhythm.MONTHLY, date("2026-06-15"),
                null, null, null);
        assertThat(renamed.categoryId()).as("the old signature keeps the category").isEqualTo(PRIVATE_CATEGORY);

        FixedCost shared = fixedCosts.update(created.id(), "Example Telecom 2", Scope.PRIVATE, eur("26.00"), Rhythm.MONTHLY, date("2026-06-15"),
                null, null, null, BOTH_CATEGORY);
        assertThat(shared.categoryId()).isEqualTo(BOTH_CATEGORY);

        FixedCost cleared = fixedCosts.update(created.id(), "Example Telecom 2", Scope.PRIVATE, eur("26.00"), Rhythm.MONTHLY, date("2026-06-15"),
                null, null, null, null);
        assertThat(cleared.categoryId()).as("no category is always allowed").isNull();

        assertThat(add("Example Gym", Scope.PRIVATE, "12.34", Rhythm.MONTHLY, "2026-06-10").categoryId()).as("the old create has none").isNull();
    }

    @Test
    void anArchivedWrongScopeOrUnknownCategoryIsRefusedAndNothingIsStored() {
        categories();
        jdbc.sql("insert into category (id, name, scope, archived, created_at) values (903, 'Test old', 'private', 1, '2026-01-01T10:00:00Z')")
                .update();
        long before = fixedCostRows();

        refuse(Reason.CATEGORY_ARCHIVED, () -> withCategory(Scope.PRIVATE, 903L));
        refuse(Reason.CATEGORY_OUT_OF_SCOPE, () -> withCategory(Scope.PRIVATE, BUSINESS_CATEGORY));
        refuse(Reason.CATEGORY_NOT_FOUND, () -> withCategory(Scope.PRIVATE, 99999L));
        assertThat(fixedCostRows()).isEqualTo(before);

        FixedCost cost = withCategory(Scope.PRIVATE, PRIVATE_CATEGORY);
        refuse(Reason.CATEGORY_ARCHIVED, () -> fixedCosts.update(cost.id(), "Example Telecom", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY,
                date("2026-06-15"), null, null, null, 903L));
        refuse(Reason.CATEGORY_OUT_OF_SCOPE, () -> fixedCosts.update(cost.id(), "Example Telecom", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY,
                date("2026-06-15"), null, null, null, BUSINESS_CATEGORY));
        assertThat(storedCategory(cost)).isEqualTo(PRIVATE_CATEGORY);
    }

    @Test
    void keepingAStoredCategoryThatWasArchivedSinceSucceedsButChangingTheScopeToOneItDoesNotFitDoesNot() {
        categories();
        FixedCost cost = withCategory(Scope.PRIVATE, PRIVATE_CATEGORY);
        jdbc.sql("update category set archived = 1 where id = ?").param(PRIVATE_CATEGORY).update();

        FixedCost edited = fixedCosts.update(cost.id(), "Example Telecom", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null,
                null, PRIVATE_CATEGORY);
        assertThat(edited.categoryId()).isEqualTo(PRIVATE_CATEGORY);
        assertThat(fixedCosts.update(cost.id(), "Example Telecom", Scope.PRIVATE, eur("31.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null)
                .categoryId()).as("the old signature").isEqualTo(PRIVATE_CATEGORY);

        jdbc.sql("update category set archived = 0 where id = ?").param(PRIVATE_CATEGORY).update();
        refuse(Reason.CATEGORY_OUT_OF_SCOPE, () -> fixedCosts.update(cost.id(), "Example Telecom", Scope.BUSINESS, eur("31.00"), Rhythm.MONTHLY,
                date("2026-06-15"), null, null, null, PRIVATE_CATEGORY));
        assertThat(fixedCosts.get(cost.id()).scope()).isEqualTo(Scope.PRIVATE);
    }

    private FixedCost telecomMatched(Long category) {
        Account account = everyday();
        FixedCost cost = fixedCosts.create("Example Telecom", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Example Telecom",
                "NL53SHOP0000000103", null, category);
        clock.set(date("2026-06-20"));
        pay(account, "2026-06-15", -2500, TransactionStatus.BOOKED, "Example Telecom", "NL53SHOP0000000103", "REF-TEL");
        fixedCosts.matchPayments();
        assertThat(fixedCosts.month(cost.id()).payment()).isPresent();
        return cost;
    }

    private long telecomPayment() {
        return jdbc.sql("select id from transactions where reference = 'REF-TEL'").query(Long.class).single();
    }

    @Test
    void theOfferedCategoryIsThatOfTheNewestMatchedTransactionTheHandChoiceBeforeTheRule() {
        categories();
        FixedCost cost = telecomMatched(null);
        assertThat(fixedCosts.offeredCategory(cost.id())).as("no category on the payment").isEmpty();

        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(BOTH_CATEGORY, telecomPayment()).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).contains(BOTH_CATEGORY);

        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-06-16T10:00:00Z')")
                .params(telecomPayment(), PRIVATE_CATEGORY).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).as("the owner's choice beats the rule").contains(PRIVATE_CATEGORY);
        assertThat(storedCategory(cost)).as("an offer is never stored").isNull();
    }

    @Test
    void nothingIsOfferedForASplitAnArchivedOrOutOfScopeCategoryOrAFixedCostWithoutAMatch() {
        categories();
        FixedCost unmatched = withCategory(Scope.PRIVATE, null);
        assertThat(fixedCosts.offeredCategory(unmatched.id())).isEmpty();

        FixedCost cost = telecomMatched(null);
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-06-16T10:00:00Z')")
                .params(telecomPayment(), BUSINESS_CATEGORY).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).as("a business category does not fit a private fixed cost").isEmpty();

        jdbc.sql("update transaction_category set category_id = ?").param(PRIVATE_CATEGORY).update();
        jdbc.sql("update category set archived = 1 where id = ?").param(PRIVATE_CATEGORY).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).as("archived").isEmpty();

        jdbc.sql("update category set archived = 0 where id = ?").param(PRIVATE_CATEGORY).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).contains(PRIVATE_CATEGORY);
        jdbc.sql("insert into transaction_split (transaction_id, amount_cents, set_at) values (?, -2500, '2026-06-16T10:00:00Z')")
                .param(telecomPayment()).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).as("a split transaction has no single category").isEmpty();
    }

    @Test
    void nothingIsOfferedFromATransferAndTheStoredCategoryOfATransferCostStays() {
        categories();
        FixedCost cost = telecomMatched(null);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(PRIVATE_CATEGORY, telecomPayment()).update();
        assertThat(fixedCosts.offeredCategory(cost.id())).contains(PRIVATE_CATEGORY);

        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(telecomPayment()).update();

        assertThat(fixedCosts.offeredCategory(cost.id())).as("a transfer is not spending").isEmpty();
    }

    @Test
    void transferCostsAreTheFixedCostsWhoseCounterpartyIbanIsOwnAndNotTheirOwnAccounts() {
        Account current = everyday();
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        FixedCost toSavings = fixedCosts.create("Monthly saving", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own savings",
                "nl24 xmpl 0000 0000 02", null);
        FixedCost toLandlord = fixedCosts.create("Example Landlord", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"),
                "Example Landlord", "NL10SHOP0000000101", null);
        FixedCost nameOnly = fixedCosts.create("Name only", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own savings", null,
                null);
        FixedCost toItself = fixedCosts.create("To itself", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own account",
                "NL51XMPL0000000001", current.id());

        assertThat(fixedCosts.transferCosts()).containsExactly(toSavings.id());

        jdbc.sql("insert into own_iban (iban, name, scope, created_at) values ('NL10SHOP0000000101', 'Listed', 'private', '2026-03-12T10:00:00Z')")
                .update();
        assertThat(fixedCosts.transferCosts()).containsExactlyInAnyOrder(toSavings.id(), toLandlord.id());
        assertThat(fixedCosts.transferCosts()).doesNotContain(nameOnly.id(), toItself.id());
    }

    @Test
    void aFixedCostMarkedByHandIsATransferWithoutAnyIbanAndTheIbanRuleStillCountsWithoutTheMark() {
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        FixedCost marked = fixedCosts.create("Move to my wallet", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null,
                null, true);
        FixedCost plain = fixedCosts.create("Example Landlord", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Example Landlord",
                null, null);
        FixedCost byIban = fixedCosts.create("Monthly saving", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own savings",
                "NL24XMPL0000000002", null, null, false);

        assertThat(marked.transferByHand()).isTrue();
        assertThat(plain.transferByHand()).isFalse();
        assertThat(fixedCosts.transferCosts()).containsExactlyInAnyOrder(marked.id(), byIban.id());
        assertThat(fixedCosts.transferCostsByIban()).containsExactly(byIban.id());

        FixedCost markedToo = fixedCosts.update(byIban.id(), byIban.name(), Scope.PRIVATE, byIban.amount(), Rhythm.MONTHLY, byIban.firstDue(),
                "Own savings", "NL24XMPL0000000002", null, null, true);
        assertThat(markedToo.transferByHand()).isTrue();
        FixedCost unmarked = fixedCosts.update(marked.id(), marked.name(), Scope.PRIVATE, marked.amount(), Rhythm.MONTHLY, marked.firstDue(), null,
                null, null, null, false);
        assertThat(unmarked.transferByHand()).isFalse();
        assertThat(fixedCosts.transferCosts()).as("the IBAN still decides without the mark").containsExactly(byIban.id());
    }

    @Test
    void theOlderUpdateKeepsTheMarkAndTheOlderCreateStoresNone() {
        FixedCost marked = fixedCosts.create("Move to my wallet", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null,
                null, true);

        fixedCosts.update(marked.id(), "Move to my wallet", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null);
        assertThat(fixedCosts.get(marked.id()).transferByHand()).isTrue();
        fixedCosts.update(marked.id(), "Move to my wallet", Scope.PRIVATE, eur("30.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null, null);
        assertThat(fixedCosts.get(marked.id()).transferByHand()).isTrue();
        assertThat(fixedCosts.create("Plain", Scope.PRIVATE, eur("5.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, null, null)
                .transferByHand()).isFalse();
    }

    @Test
    void theMarkAloneKeepsTheMatchingLinks() {
        FixedCost cost = telecomMatched(null);

        fixedCosts.update(cost.id(), cost.name(), Scope.PRIVATE, cost.amount(), Rhythm.MONTHLY, cost.firstDue(), "Example Telecom",
                "NL53SHOP0000000103", null, null, true);

        assertThat(fixedCosts.month(cost.id()).payment()).as("the link stays").isPresent();
    }

    @Test
    void transfersWithinIgnoresTheMark() {
        Account current = everyday();
        FixedCost marked = fixedCosts.create("Move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), null, null, current.id(), null,
                true);

        assertThat(fixedCosts.transfersWithin(Set.of(current.id()))).doesNotContain(marked.id());
    }

    @Test
    void transfersWithinAreTheFixedCostsPaidToOneOfTheGivenAccountsAndNotToTheirOwn() {
        Account current = everyday();
        Account second = accounts.addManual("Second current", Scope.PRIVATE, Kind.CURRENT, "NL12XMPL0000000005");
        Account noIban = accounts.addManual("No IBAN", Scope.PRIVATE, Kind.CURRENT, null);
        FixedCost toSecond = fixedCosts.create("Move", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own", "nl12 xmpl 0000 0000 05",
                current.id());
        FixedCost noAccount = fixedCosts.create("Move, no account", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own",
                "NL12XMPL0000000005", null);
        FixedCost toItself = fixedCosts.create("To itself", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"), "Own", "NL12XMPL0000000005",
                second.id());
        FixedCost toLandlord = fixedCosts.create("Example Landlord", Scope.PRIVATE, eur("25.00"), Rhythm.MONTHLY, date("2026-06-15"),
                "Example Landlord", ENERGY_IBAN, current.id());

        assertThat(fixedCosts.transfersWithin(Set.of())).isEmpty();
        assertThat(fixedCosts.transfersWithin(Set.of(noIban.id()))).isEmpty();
        assertThat(fixedCosts.transfersWithin(Set.of(current.id()))).isEmpty();
        assertThat(fixedCosts.transfersWithin(Set.of(current.id(), second.id()))).containsExactlyInAnyOrder(toSecond.id(), noAccount.id());
        assertThat(fixedCosts.transfersWithin(Set.of(second.id()))).doesNotContain(toItself.id(), toLandlord.id());
    }

    @Test
    void matchingNeverWritesACategoryToAFixedCost() {
        categories();
        FixedCost cost = telecomMatched(null);
        jdbc.sql("update transactions set rule_category_id = ? where id = ?").params(PRIVATE_CATEGORY, telecomPayment()).update();

        fixedCosts.matchPayments();
        fixedCosts.matchPayments();

        assertThat(storedCategory(cost)).isNull();
        assertThat(fixedCosts.offeredCategory(cost.id())).contains(PRIVATE_CATEGORY);
    }

    @Test
    void matchedTransactionsAreTheMatchesTheOwnerDidNotUntick() {
        Account account = everyday();
        FixedCost cost = energy();
        long payment = paidEnergy(account, "2026-06-15", -10000, "REF-1");
        long other = pay(account, "2026-06-16", -500, TransactionStatus.BOOKED, "Corner Grocery", "NL10SHOP0000000103", "REF-2");
        fixedCosts.matchPayments();

        assertThat(fixedCosts.matchedTransactions()).containsExactly(payment).doesNotContain(other);

        fixedCosts.untick(cost.id());

        assertThat(fixedCosts.matchedTransactions()).as("an untick: the row is ordinary spending again").isEmpty();
    }

    // ----- a charge at the end of a month that is booked in the next one (found in the code review of 23 December 2026)

    private List<String> toCome(String day) {
        return fixedCosts.chargesToCome(Scope.PRIVATE, date(day), date("2026-08-31")).stream().map(m -> m.expected().orElseThrow() + (m.overdue() ? " overdue" : "")).toList();
    }

    @Test
    void aChargeDueOnTheLastDayStaysToComeIntoTheNextMonthUntilItIsPaidOrItsWindowCloses() {
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        clock.set(date("2026-07-31"));
        FixedCost rent = fixedCosts.create("Rent", Scope.PRIVATE, eur("1000.00"), Rhythm.MONTHLY, date("2026-07-31"), "Example Landlord", "NL80SHOP0000000102", null);
        assertThat(toCome("2026-07-31")).containsExactly("2026-07-31", "2026-08-31");

        clock.set(date("2026-08-01"));
        assertThat(toCome("2026-08-01")).containsExactly("2026-07-31 overdue", "2026-08-31");
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToComeTotal()).isEqualTo(eur("2000.00"));
        assertThat(fixedCosts.month(rent.id()).expected()).as("the month of the page is this one").contains(date("2026-08-31"));

        clock.set(date("2026-08-07"));
        assertThat(toCome("2026-08-07")).hasSize(2);
        clock.set(date("2026-08-08"));
        assertThat(toCome("2026-08-08")).as("the missing flag is about it from now on").containsExactly("2026-08-31");

        clock.set(date("2026-08-03"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(date("2026-08-03"), null, -100_000, "EUR", "Example Landlord",
                "NL80SHOP0000000102", "Fictional", TransactionStatus.BOOKED, "rent-july", "raw")));
        assertThat(toCome("2026-08-03")).containsExactly("2026-08-31");
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToComeTotal()).isEqualTo(eur("1000.00"));
    }

    @Test
    void aFixedCostWithoutACounterpartyIsNotCarriedIntoTheNextMonthBecauseNothingWouldEverMarkItPaid() {
        clock.set(date("2026-07-31"));
        fixedCosts.create("Rent", Scope.PRIVATE, eur("1000.00"), Rhythm.MONTHLY, date("2026-07-31"), null, null, null);
        clock.set(date("2026-08-01"));

        assertThat(toCome("2026-08-01")).containsExactly("2026-08-31");
    }

    // ----- one payment pays one fixed cost (found in the same review)

    private void insurance(Account account, String day, long cents, String reference) {
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(date(day), null, cents, "EUR", "Example Insurance",
                "NL53SHOP0000000103", "Fictional", TransactionStatus.BOOKED, reference, "raw")));
        fixedCosts.matchPayments();
    }

    private List<String> statuses() {
        return fixedCosts.months(Scope.PRIVATE).stream().map(m -> m.cost().name() + " " + m.status()).toList();
    }

    @Test
    void aChargeAtAnotherPricePaysOnlyTheFixedCostOfTheCounterpartyWithTheClosestAmount() {
        clock.set(date("2026-07-16"));
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        FixedCost car = fixedCosts.create("Car insurance", Scope.PRIVATE, eur("50.00"), Rhythm.MONTHLY, date("2026-07-15"), "Example Insurance", "NL53SHOP0000000103", null);
        FixedCost home = fixedCosts.create("Home insurance", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-07-15"), "Example Insurance", "NL53SHOP0000000103", null);

        insurance(everyday, "2026-07-15", -6_500, "r1");

        assertThat(statuses()).containsExactly("Car insurance PAID", "Home insurance STILL_TO_COME");
        assertThat(fixedCosts.flags(car.id())).singleElement().satisfies(f -> assertThat(f.isPriceChange()).isTrue());
        assertThat(fixedCosts.flags(home.id())).as("it is not the home insurance's price").isEmpty();

        insurance(everyday, "2026-07-16", -2_800, "r2");
        assertThat(statuses()).as("a second charge pays the other one").containsExactly("Car insurance PAID", "Home insurance PAID");
        assertThat(fixedCosts.month(home.id()).payment().orElseThrow().amount().cents()).isEqualTo(-2_800);
    }

    @Test
    void aFixedCostWhoseSiblingTookTheOnlyChargeIsReportedMissingAndInTheHistory() {
        clock.set(date("2026-07-16"));
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        FixedCost car = fixedCosts.create("Car insurance", Scope.PRIVATE, eur("50.00"), Rhythm.MONTHLY, date("2026-07-15"), "Example Insurance", "NL53SHOP0000000103", null);
        FixedCost home = fixedCosts.create("Home insurance", Scope.PRIVATE, eur("20.00"), Rhythm.MONTHLY, date("2026-07-15"), "Example Insurance", "NL53SHOP0000000103", null);
        insurance(everyday, "2026-07-15", -6_500, "r1");

        clock.set(date("2026-07-24"));
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(date("2026-07-24"), null, -1_000, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional", TransactionStatus.BOOKED, "g1", "raw")));
        assertThat(fixedCosts.flags(home.id())).singleElement().satisfies(f -> assertThat(f.isMissing()).isTrue());

        clock.set(date("2026-08-10"));
        assertThat(fixedCosts.history(Scope.PRIVATE).get(car.id()).getFirst().kind()).isEqualTo(FixedCostHistoryEntry.Kind.PAID_BY_MATCH);
        assertThat(fixedCosts.history(Scope.PRIVATE).get(home.id()).getFirst().kind()).isEqualTo(FixedCostHistoryEntry.Kind.MISSING);
    }

    @Test
    void threeFixedCostsOfOneCounterpartyInARowOfOverlappingWindowsNeverShareAPayment() {
        clock.set(date("2026-07-20"));
        Account everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        FixedCost car = fixedCosts.create("Car insurance", Scope.PRIVATE, eur("14.00"), Rhythm.MONTHLY, date("2026-07-05"), "Example Insurance", "NL53SHOP0000000103", null);
        fixedCosts.create("Home insurance", Scope.PRIVATE, eur("40.00"), Rhythm.MONTHLY, date("2026-07-12"), "Example Insurance", "NL53SHOP0000000103", null);
        fixedCosts.create("Travel insurance", Scope.PRIVATE, eur("53.00"), Rhythm.MONTHLY, date("2026-07-19"), "Example Insurance", "NL53SHOP0000000103", null);

        insurance(everyday, "2026-07-08", -2_800, "r1");
        insurance(everyday, "2026-07-15", -4_700, "r2");

        List<Long> payments = fixedCosts.months(Scope.PRIVATE).stream().flatMap(m -> m.payment().stream()).map(Transaction::id).toList();
        assertThat(payments).as("two payments pay two of the three").hasSize(2).doesNotHaveDuplicates();
        assertThat(fixedCosts.month(car.id()).status()).as("the furthest amount waits").isEqualTo(FixedCostMonth.Status.STILL_TO_COME);
    }
}
