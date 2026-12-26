package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.SavingsGoal.Status;
import finances.accounts.SavingsGoalException.Reason;
import finances.money.Money;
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
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The savings goals on a real, migrated SQLite file, without the web layer. */
class SavingsGoalServiceTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 6, 15);

    private AccountService accounts;
    private SavingsGoalService goals;
    private Account savings;
    private JdbcClient jdbcClient;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbcClient = jdbc;
        accounts = new AccountService(jdbc, NOW);
        goals = new SavingsGoalService(jdbc, NOW, accounts);
        savings = accounts.addManual("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, "");
        accounts.addBalance(savings.id(), eur("1234.56"), TODAY);
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private void refused(Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SavingsGoalException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private SavingsGoal bike(String share) {
        return goals.add(savings.id(), "New bike", eur("1000.00"), TODAY.plusMonths(7), Money.parse(share));
    }

    private SavingsGoal holiday(String share) {
        return goals.add(savings.id(), "Holiday", eur("1200.00"), null, Money.parse(share));
    }

    private AccountGoals view() {
        return goals.ofAccount(accounts.get(savings.id()));
    }

    @Test
    void aGoalCanBeAddedToASavingsAndToAnInvestmentAccount() {
        Account fund = accounts.addManual("Example fund", Scope.PRIVATE, Kind.INVESTMENT, "");
        SavingsGoal one = goals.add(savings.id(), "  New bike ", eur("1000.00"), TODAY.plusMonths(7), eur("500.00"));
        SavingsGoal two = goals.add(fund.id(), "Pension top-up", eur("5000.00"), null, null);

        assertThat(one.name()).isEqualTo("New bike");
        assertThat(one.status()).isEqualTo(Status.ACTIVE);
        assertThat(one.share()).isEqualTo(eur("500.00"));
        assertThat(two.share()).isNull();
        assertThat(two.targetDate()).isNull();
    }

    @Test
    void anAccountThatCannotHaveAGoalIsRefusedWithItsReason() {
        Account current = accounts.addManual("Current", Scope.PRIVATE, Kind.CURRENT, "");
        Account debt = accounts.addManual("Loan", Scope.PRIVATE, Kind.DEBT, "");
        Account old = accounts.addManual("Old savings", Scope.PRIVATE, Kind.SAVINGS, "");
        accounts.archive(old.id());
        Account bookkeeping = accounts.ensureBookkeepingAccount();

        refused(Reason.NOT_SAVINGS_OR_INVESTMENT, () -> goals.add(current.id(), "Goal", eur("10.00"), null, null));
        refused(Reason.NOT_SAVINGS_OR_INVESTMENT, () -> goals.add(debt.id(), "Goal", eur("10.00"), null, null));
        refused(Reason.ARCHIVED, () -> goals.add(old.id(), "Goal", eur("10.00"), null, null));
        refused(Reason.BOOKKEEPING, () -> goals.add(bookkeeping.id(), "Goal", eur("10.00"), null, null));
        refused(Reason.NOT_FOUND, () -> goals.add(9_999, "Goal", eur("10.00"), null, null));
    }

    @Test
    void theInputIsCheckedWithItsOwnReason() {
        refused(Reason.NAME_REQUIRED, () -> goals.add(savings.id(), "  ", eur("10.00"), null, null));
        refused(Reason.NAME_TOO_LONG, () -> goals.add(savings.id(), "x".repeat(101), eur("10.00"), null, null));
        refused(Reason.TARGET_ZERO, () -> goals.add(savings.id(), "Goal", eur("0.00"), null, null));
        refused(Reason.TARGET_TOO_LARGE, () -> goals.add(savings.id(), "Goal", Money.eur(10_000_000_001L), null, null));
        refused(Reason.DATE_IN_PAST, () -> goals.add(savings.id(), "Goal", eur("10.00"), TODAY.minusDays(1), null));
        refused(Reason.DATE_TOO_FAR, () -> goals.add(savings.id(), "Goal", eur("10.00"), TODAY.plusYears(50).plusDays(1), null));
        assertThat(goals.add(savings.id(), "Goal", eur("10.00"), TODAY, null).targetDate()).isEqualTo(TODAY);
        assertThatThrownBy(() -> SavingsGoalService.parseTarget("-10.00")).isInstanceOfSatisfying(SavingsGoalException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.TARGET_SIGNED));
        assertThatThrownBy(() -> SavingsGoalService.parseTarget("+10.00")).isInstanceOfSatisfying(SavingsGoalException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.TARGET_SIGNED));
        assertThatThrownBy(() -> SavingsGoalService.parseShare("-1.00")).isInstanceOfSatisfying(SavingsGoalException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.SHARE_SIGNED));
        assertThat(SavingsGoalService.parseShare(" ")).isNull();
        assertThat(SavingsGoalService.parseShare("0")).isEqualTo(eur("0.00"));
        assertThat(SavingsGoalService.parseDate("")).isNull();
        assertThatThrownBy(() -> SavingsGoalService.parseDate("tomorrow")).isInstanceOfSatisfying(SavingsGoalException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.DATE_INVALID));
    }

    @Test
    void aLoneGoalWithoutAShareTakesTheWholeBalance() {
        goals.add(savings.id(), "Everything", eur("2000.00"), null, null);

        AccountGoals view = view();
        assertThat(view.open()).hasSize(1);
        assertThat(view.open().getFirst().progress()).isEqualTo(eur("1234.56"));
        assertThat(view.open().getFirst().balanceDate()).isEqualTo(TODAY);
        assertThat(view.unassigned()).isEqualTo(eur("0.00"));
        assertThat(view.underWater()).isFalse();
        assertThat(view.open().getFirst().wholeBalance()).isTrue();
    }

    @Test
    void severalGoalsWithoutAShareAreFilledInTurnFromWhatTheSharesLeave() {
        SavingsGoal noDate = goals.add(savings.id(), "Buffer", eur("5000.00"), null, null);
        SavingsGoal later = goals.add(savings.id(), "Holiday", eur("400.00"), TODAY.plusMonths(8), null);
        SavingsGoal sooner = goals.add(savings.id(), "New bike", eur("300.00"), TODAY.plusMonths(2), null);
        SavingsGoal fixed = goals.add(savings.id(), "Winter tyres", eur("200.00"), null, eur("100.00"));

        AccountGoals view = view();
        assertThat(view.open()).extracting(s -> s.goal().id()).as("in the order they are filled").containsExactly(fixed.id(), sooner.id(), later.id(), noDate.id());
        assertThat(view.open()).extracting(s -> s.progress().cents()).containsExactly(10_000L, 30_000L, 40_000L, 43_456L);
        assertThat(view.open()).noneMatch(SavingsGoalStanding::wholeBalance);
        assertThat(view.open().get(1).targetMet()).isTrue();
        assertThat(view.assigned()).isEqualTo(eur("1234.56"));
        assertThat(view.unassigned()).isEqualTo(eur("0.00"));

        // Money taken out leaves the last goal first, and a share is still never lowered.
        accounts.addBalance(savings.id(), eur("350.00"), TODAY);
        assertThat(view().open()).extracting(s -> s.progress().cents()).containsExactly(10_000L, 25_000L, 0L, 0L);
        assertThat(view().underWater()).isFalse();
        accounts.addBalance(savings.id(), eur("50.00"), TODAY);
        assertThat(view().open()).extracting(s -> s.progress().cents()).containsExactly(10_000L, 0L, 0L, 0L);
        assertThat(view().shortfall()).isEqualTo(eur("50.00"));
        assertThat(view().open()).extracting(SavingsGoalStanding::underWater).as("only a share can be under water").containsExactly(true, false, false, false);

        // A paused goal waits for the others, a reached one lets go of its money, and what is over belongs to no goal.
        accounts.addBalance(savings.id(), eur("500.00"), TODAY);
        goals.pause(sooner.id());
        assertThat(view().open()).extracting(s -> s.goal().id()).containsExactly(fixed.id(), later.id(), noDate.id(), sooner.id());
        assertThat(view().open()).extracting(s -> s.progress().cents()).containsExactly(10_000L, 40_000L, 0L, 0L);
        goals.markReached(noDate.id());
        goals.remove(sooner.id());
        accounts.addBalance(savings.id(), eur("700.00"), TODAY);
        assertThat(view().open()).extracting(s -> s.progress().cents()).containsExactly(10_000L, 40_000L);
        assertThat(view().unassigned()).isEqualTo(eur("200.00"));
        assertThat(goals.reopen(noDate.id()).isOpen()).isTrue();
    }

    @Test
    void aSharedGoalStillHasToFitBesideGoalsWithoutAShare() {
        goals.add(savings.id(), "Everything", eur("2000.00"), null, null);
        refused(Reason.SHARES_EXCEED_BALANCE, () -> holiday("1234.57"));
        holiday("1234.56");
        assertThat(view().open()).extracting(s -> s.progress().cents()).containsExactly(123_456L, 0L);
    }

    @Test
    void theGrowthOfTheBalanceSaysWhenEachGoalIsReached() {
        // The 1.00 of before is older than the six months looked at.
        accounts.addBalance(savings.id(), eur("1.00"), TODAY.minusMonths(9));
        accounts.addBalance(savings.id(), eur("634.56"), TODAY.minusMonths(6));
        goals.add(savings.id(), "New bike", eur("1434.56"), TODAY.plusMonths(2), null);
        goals.add(savings.id(), "Holiday", eur("300.00"), TODAY.plusMonths(4), null);
        goals.add(savings.id(), "Buffer", eur("1000000.00"), null, null);

        List<SavingsGoalStanding> open = view().open();
        assertThat(open.get(0).pace().since()).isEqualTo(TODAY.minusMonths(6));
        assertThat(open.get(0).pace().aMonth().cents()).as("600.00 in 182 days").isEqualTo(10_034);
        assertThat(open.get(0).pace().reached()).as("200.00 to go at about 100.00").isEqualTo(YearMonth.of(2026, 8));
        assertThat(open.get(0).pace().late()).isFalse();
        assertThat(open.get(1).pace().reached()).as("it waits for the bike: 500.00 to go").isEqualTo(YearMonth.of(2026, 11));
        assertThat(open.get(1).pace().late()).as("its date is in October").isTrue();
        assertThat(open.get(2).pace().reached()).as("too far away to name a month").isNull();
    }

    @Test
    void nothingIsSaidAboutThePaceWithoutAHistoryForAShareForAnInvestmentAndForAPausedGoal() {
        SavingsGoal goal = goals.add(savings.id(), "New bike", eur("5000.00"), null, null);
        assertThat(view().open().getFirst().pace()).as("one balance").isNull();
        accounts.addBalance(savings.id(), eur("1000.00"), TODAY.minusDays(59));
        assertThat(view().open().getFirst().pace()).as("less than sixty days").isNull();
        accounts.addBalance(savings.id(), eur("2000.00"), TODAY.minusDays(90));
        assertThat(view().open().getFirst().pace().reached()).as("the balance fell").isNull();
        accounts.addBalance(savings.id(), eur("900.00"), TODAY.minusDays(100));
        assertThat(view().open().getFirst().pace().reached()).isNotNull();
        goals.pause(goal.id());
        assertThat(view().open().getFirst().pace()).isNull();
        goals.resume(goal.id());
        goals.update(goal.id(), "New bike", eur("5000.00"), null, eur("100.00"));
        assertThat(view().open().getFirst().pace()).as("a share does not grow with the balance").isNull();

        Account fund = accounts.addManual("Example fund", Scope.PRIVATE, Kind.INVESTMENT, "");
        accounts.addBalance(fund.id(), eur("1000.00"), TODAY.minusDays(100));
        accounts.addBalance(fund.id(), eur("2000.00"), TODAY);
        goals.add(fund.id(), "Pension", eur("5000.00"), null, null);
        assertThat(goals.ofAccount(accounts.get(fund.id())).open().getFirst().pace()).as("the market moves it").isNull();
    }

    @Test
    void sharesShowTheirProgressAndWhatIsNotAssigned() {
        bike("500.00");
        holiday("600.00");

        AccountGoals view = view();
        assertThat(view.open()).extracting(s -> s.progress().cents()).containsExactly(50_000L, 60_000L);
        assertThat(view.assigned()).isEqualTo(eur("1100.00"));
        assertThat(view.unassigned()).isEqualTo(eur("134.56"));
        assertThat(view.underWater()).isFalse();
        assertThat(view.open().getFirst().stillNeeded()).isEqualTo(eur("500.00"));
        assertThat(view.open().getFirst().percent()).isEqualTo(50);
        assertThat(view.open().getFirst().monthly()).isEqualTo(eur("71.43"));
        assertThat(view.open().get(1).monthly()).isNull(); // no date
    }

    @Test
    void sharesThatAddUpToMoreThanTheBalanceAreRefusedButTheBalanceItselfIsAccepted() {
        bike("500.00");
        SavingsGoal second = holiday("600.00");

        refused(Reason.SHARES_EXCEED_BALANCE, () -> goals.update(second.id(), "Holiday", eur("1200.00"), null, eur("734.57")));
        goals.update(second.id(), "Holiday", eur("1200.00"), null, eur("734.56"));
        assertThat(view().unassigned()).isEqualTo(eur("0.00"));
        refused(Reason.SHARES_EXCEED_BALANCE, () -> goals.add(savings.id(), "Third", eur("10.00"), null, eur("0.01")));
    }

    @Test
    void onAnUnderWaterAccountAGoalCanBeRenamedOrGetALowerShareButNotAHigherOne() {
        SavingsGoal first = bike("500.00");
        SavingsGoal second = holiday("600.00");
        accounts.addBalance(savings.id(), eur("300.00"), TODAY);

        goals.update(first.id(), "New bike renamed", eur("1000.00"), TODAY.plusMonths(7), eur("500.00"));
        refused(Reason.SHARES_EXCEED_BALANCE, () -> goals.update(first.id(), "New bike", eur("1000.00"), null, eur("500.01")));
        goals.update(first.id(), "New bike", eur("1000.00"), null, eur("100.00"));
        goals.update(second.id(), "Holiday", eur("1200.00"), null, eur("200.00"));

        AccountGoals view = view();
        assertThat(view.underWater()).isFalse();
        assertThat(view.unassigned()).isEqualTo(eur("0.00"));
        refused(Reason.SHARES_EXCEED_BALANCE, () -> goals.add(savings.id(), "Third", eur("10.00"), null, eur("0.01")));
    }

    @Test
    void withNoBalanceOnlyAZeroShareOrNoShareIsAccepted() {
        Account fresh = accounts.addManual("Fresh", Scope.PRIVATE, Kind.SAVINGS, "");

        refused(Reason.SHARES_EXCEED_BALANCE, () -> goals.add(fresh.id(), "Goal", eur("10.00"), null, eur("1.00")));
        SavingsGoal goal = goals.add(fresh.id(), "Goal", eur("10.00"), null, eur("0.00"));

        AccountGoals view = goals.ofAccount(fresh);
        assertThat(view.hasBalance()).isFalse();
        assertThat(view.open().getFirst().goal().id()).isEqualTo(goal.id());
        assertThat(view.open().getFirst().hasProgress()).isFalse();
        assertThat(view.open().getFirst().hasMonthly()).isFalse();
        assertThat(view.unassigned()).isNull();
    }

    @Test
    void aWithdrawalMakesTheGoalsUnderWaterWithoutChangingThemAndADepositBringsThemBack() {
        bike("500.00");
        holiday("600.00");

        accounts.addBalance(savings.id(), eur("1000.00"), TODAY);
        AccountGoals low = view();
        assertThat(low.underWater()).isTrue();
        assertThat(low.shortfall()).isEqualTo(eur("100.00"));
        assertThat(low.unassigned()).isEqualTo(eur("0.00"));
        assertThat(low.open()).extracting(s -> s.progress().cents()).containsExactly(50_000L, 60_000L);
        assertThat(low.open()).allMatch(SavingsGoalStanding::underWater);
        assertThat(goals.get(low.open().getFirst().goal().id()).share()).isEqualTo(eur("500.00"));

        accounts.addBalance(savings.id(), eur("1234.56"), TODAY);
        AccountGoals back = view();
        assertThat(back.underWater()).isFalse();
        assertThat(back.open()).noneMatch(SavingsGoalStanding::underWater);
    }

    @Test
    void monthlyAmountsFollowTheDateAndTheStatus() {
        SavingsGoal tomorrow = goals.add(savings.id(), "Tomorrow", eur("100.00"), TODAY.plusDays(1), eur("40.00"));
        SavingsGoal met = goals.add(savings.id(), "Met", eur("100.00"), TODAY.plusMonths(3), eur("100.00"));

        AccountGoals view = view();
        assertThat(view.open().getFirst().monthly()).isEqualTo(eur("60.00"));
        assertThat(view.open().get(1).monthly()).isNull();
        assertThat(view.open().get(1).targetMet()).isTrue();
        assertThat(view.open().get(1).stillNeeded()).isEqualTo(eur("0.00"));

        goals.pause(tomorrow.id());
        assertThat(view().open().getFirst().monthly()).isNull();
        assertThat(goals.get(tomorrow.id()).share()).isEqualTo(eur("40.00"));
        refused(Reason.ALREADY_PAUSED, () -> goals.pause(tomorrow.id()));
        goals.resume(tomorrow.id());
        assertThat(view().open().getFirst().monthly()).isEqualTo(eur("60.00"));
        refused(Reason.NOT_PAUSED, () -> goals.resume(met.id()));
    }

    @Test
    void aGoalPastItsDateStaysOpenFlaggedWithNoMonthlyAmount() {
        // A date in the past cannot be typed in, so the day moves on instead.
        SavingsGoal goal = goals.add(savings.id(), "Soon", eur("1000.00"), TODAY.plusDays(1), eur("500.00"));
        Clock later = Clock.fixed(Instant.parse("2026-06-20T10:00:00Z"), ZoneOffset.UTC);
        AccountService laterAccounts = new AccountService(jdbcClient, later);
        SavingsGoalService laterGoals = new SavingsGoalService(jdbcClient, later, laterAccounts);

        SavingsGoalStanding standing = laterGoals.ofAccount(laterAccounts.get(savings.id())).open().getFirst();
        assertThat(standing.goal().id()).isEqualTo(goal.id());
        assertThat(standing.pastDate()).isTrue();
        assertThat(standing.stillNeeded()).isEqualTo(eur("500.00"));
        assertThat(standing.monthly()).isNull();
        assertThat(standing.goal().isOpen()).isTrue();
        // the unchanged date that has passed may stay when the goal is edited
        laterGoals.update(goal.id(), "Soon renamed", eur("1000.00"), TODAY.plusDays(1), eur("500.00"));
        refused(Reason.DATE_IN_PAST, () -> laterGoals.update(goal.id(), "Soon", eur("1000.00"), TODAY.plusDays(2), eur("500.00")));
    }

    @Test
    void reachedReleasesTheShareAndReopenChecksItAgain() {
        SavingsGoal first = bike("500.00");
        SavingsGoal second = holiday("600.00");

        goals.markReached(first.id());
        AccountGoals view = view();
        assertThat(view.reached()).hasSize(1);
        assertThat(view.open()).hasSize(1);
        assertThat(view.unassigned()).isEqualTo(eur("634.56"));
        assertThat(view.reached().getFirst().monthly()).isNull();
        refused(Reason.IS_REACHED, () -> goals.update(first.id(), "New bike", eur("1000.00"), null, eur("500.00")));
        refused(Reason.IS_REACHED, () -> goals.pause(first.id()));
        refused(Reason.IS_REACHED, () -> goals.markReached(first.id()));

        goals.update(second.id(), "Holiday", eur("1200.00"), null, eur("750.00"));
        refused(Reason.SHARES_EXCEED_BALANCE, () -> goals.reopen(first.id()));
        goals.update(second.id(), "Holiday", eur("1200.00"), null, eur("600.00"));
        assertThat(goals.reopen(first.id()).status()).isEqualTo(Status.ACTIVE);
        refused(Reason.NOT_REACHED, () -> goals.reopen(first.id()));
    }

    @Test
    void aGoalOnAnArchivedAccountIsRefusedButStaysVisibleAndCanBeReachedOrRemoved() {
        SavingsGoal goal = bike("500.00");
        accounts.archive(savings.id());

        refused(Reason.ARCHIVED, () -> goals.update(goal.id(), "New bike", eur("1000.00"), null, eur("500.00")));
        refused(Reason.ARCHIVED, () -> goals.pause(goal.id()));
        assertThat(goals.everyAccountWithGoals()).hasSize(1);
        assertThat(goals.eligibleAccounts()).isEmpty();

        goals.markReached(goal.id());
        assertThat(goals.get(goal.id()).status()).isEqualTo(Status.REACHED);
        refused(Reason.ARCHIVED, () -> goals.reopen(goal.id()));
        goals.remove(goal.id());
        assertThat(goals.find(goal.id())).isEmpty();
    }

    @Test
    void removeDeletesOnlyThatGoalAndAnUnknownGoalIsNotFound() {
        SavingsGoal first = bike("500.00");
        SavingsGoal second = holiday("600.00");

        goals.remove(first.id());

        assertThat(goals.find(first.id())).isEmpty();
        assertThat(goals.get(second.id()).name()).isEqualTo("Holiday");
        refused(Reason.NOT_FOUND, () -> goals.remove(first.id()));
        refused(Reason.NOT_FOUND, () -> goals.pause(9_999));
    }

    @Test
    void anAccountWithAnOpenGoalCannotBecomeAnotherKindButSavingsCanBecomeInvestment() {
        SavingsGoal goal = bike("500.00");

        assertThatThrownBy(() -> accounts.update(savings.id(), "Sample Savings Bank savings", Scope.PRIVATE, Kind.CURRENT, ""))
                .isInstanceOfSatisfying(AccountException.class, e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.KIND_CHANGE_HAS_GOALS));
        assertThat(accounts.update(savings.id(), "Sample Savings Bank savings", Scope.PRIVATE, Kind.INVESTMENT, "").kind()).isEqualTo(Kind.INVESTMENT);

        goals.markReached(goal.id());
        assertThat(accounts.update(savings.id(), "Sample Savings Bank savings", Scope.PRIVATE, Kind.CURRENT, "").kind()).isEqualTo(Kind.CURRENT);
    }

    @Test
    void theExportReadsGoalsInIdOrderInBatches() {
        SavingsGoal first = bike("500.00");
        SavingsGoal second = holiday("600.00");

        List<SavingsGoal> firstBatch = goals.batch(null, 1);
        assertThat(firstBatch).extracting(SavingsGoal::id).containsExactly(first.id());
        assertThat(goals.batch(first.id(), 10)).extracting(SavingsGoal::id).containsExactly(second.id());
    }

    @Test
    void whatTheBalanceIsShortOfTheSharesOrOfZeroIsSavedFirst() {
        // 600.00 in 182 days: 100.34 a month in every part of this test.
        accounts.addBalance(savings.id(), eur("634.56"), TODAY.minusMonths(6));
        SavingsGoal fixed = goals.add(savings.id(), "Winter tyres", eur("2000.00"), null, eur("1234.56"));
        goals.add(savings.id(), "Holiday", eur("400.00"), null, null);
        assertThat(view().open().get(1).pace().reached()).as("400.00 at 100.34").isEqualTo(YearMonth.of(2026, 10));

        jdbcClient.sql("update savings_goal set share_cents = ? where id = ?").params(143_456, fixed.id()).update();
        assertThat(view().shortfall()).isEqualTo(eur("200.00"));
        assertThat(view().open().get(1).pace().reached()).as("200.00 short of the share comes first").isEqualTo(YearMonth.of(2026, 12));

        goals.remove(fixed.id());
        accounts.addBalance(savings.id(), eur("-800.00"), TODAY.minusMonths(6));
        accounts.addBalance(savings.id(), eur("-200.00"), TODAY);
        assertThat(view().open().getFirst().progress()).isEqualTo(eur("0.00"));
        assertThat(view().open().getFirst().pace().reached()).as("200.00 below zero comes first").isEqualTo(YearMonth.of(2026, 12));
    }
}
