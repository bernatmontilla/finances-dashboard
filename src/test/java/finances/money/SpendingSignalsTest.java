package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.SpendingSignals.Above;
import finances.money.SpendingSignals.High;
import finances.money.SpendingSignals.Level;
import finances.money.SpendingSignals.Sensitivity;
import finances.money.SpendingSignals.Spent;
import finances.money.SpendingSignals.Use;
import finances.money.SpendingSignals.Week;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The rules of docs/decisions/spending-messages.md. Fictional data only. */
class SpendingSignalsTest {

    private static final LocalDate TO = LocalDate.parse("2027-03-09");
    private static final Optional<LocalDate> LONG_AGO = Optional.of(LocalDate.parse("2026-01-01"));
    private static final long GROCERIES = 1;
    private static final long OUT = 2;

    private static Spent spent(LocalDate on, Long category, String payee, long cents) {
        return new Spent(on, category, payee, cents);
    }

    /** The same payment on the last day of each of the weeks before. */
    private static List<Spent> everyWeekBefore(int weeks, Long category, String payee, long cents) {
        List<Spent> payments = new ArrayList<>();
        for (int back = 1; back <= weeks; back++) {
            payments.add(spent(TO.minusWeeks(back), category, payee, cents));
        }
        return payments;
    }

    private static Week week(List<Spent> before, Spent... now) {
        List<Spent> all = new ArrayList<>(before);
        all.addAll(List.of(now));
        return SpendingSignals.week(TO, LONG_AGO, all, true);
    }

    // ----- the week

    @Test
    void aWeekIsSevenDaysAgainstTheAverageOfTheTwelveWeeksBeforeIt() {
        List<Spent> before = everyWeekBefore(13, GROCERIES, "Corner Grocery", 5_000);
        before.set(12, spent(TO.minusWeeks(13), GROCERIES, "Corner Grocery", 999_900)); // the thirteenth week back does not count

        Week week = week(before, spent(TO.minusDays(6), GROCERIES, "Corner Grocery", 3_000), spent(TO, GROCERIES, "Corner Grocery", 4_000),
                spent(TO.plusDays(1), GROCERIES, "Corner Grocery", 7_777));

        assertThat(week).isEqualTo(new Week(LocalDate.parse("2027-03-03"), TO, 12, 7_000, OptionalLong.of(5_000),
                Optional.of(new Above(GROCERIES, 2_000, Optional.of("Corner Grocery"))), true));
        assertThat(week.differenceCents()).hasValue(2_000);
    }

    @Test
    void weeksWithoutSpendingCountInTheUsualOne() {
        assertThat(week(List.of(spent(TO.minusWeeks(2), GROCERIES, "Corner Grocery", 12_000))).usualCents()).hasValue(1_000);
    }

    @Test
    void onlyWholeWeeksOfHistoryCountAndBelowFourThereIsNoUsualWeek() {
        List<Spent> four = everyWeekBefore(4, GROCERIES, "Corner Grocery", 5_000);
        LocalDate startOfFourth = LocalDate.parse("2027-02-03");

        assertThat(SpendingSignals.week(TO, Optional.of(startOfFourth), four, true).weeks()).isEqualTo(4);
        assertThat(SpendingSignals.week(TO, Optional.of(startOfFourth), four, true).usualCents()).hasValue(5_000);
        Week tooShort = SpendingSignals.week(TO, Optional.of(startOfFourth.plusDays(1)), four, true);
        assertThat(tooShort.weeks()).isZero();
        assertThat(tooShort.usualCents()).isEmpty();
        assertThat(tooShort.level()).isEmpty();
        assertThat(tooShort.differenceCents()).isEmpty();
        assertThat(SpendingSignals.week(TO, Optional.empty(), List.of(), true).usualCents()).isEmpty();
    }

    @Test
    void upToATenthOffIsAsUsual() {
        List<Spent> before = everyWeekBefore(12, GROCERIES, "Corner Grocery", 10_000);

        assertThat(week(before, spent(TO, GROCERIES, "Corner Grocery", 11_000)).level()).contains(Level.USUAL);
        assertThat(week(before, spent(TO, GROCERIES, "Corner Grocery", 11_001)).level()).contains(Level.MORE);
        assertThat(week(before, spent(TO, GROCERIES, "Corner Grocery", 9_000)).level()).contains(Level.USUAL);
        assertThat(week(before, spent(TO, GROCERIES, "Corner Grocery", 8_999)).level()).contains(Level.LESS);
        assertThat(week(List.of()).level()).as("nothing at all").contains(Level.USUAL);
    }

    @Test
    void whenDaysMayBeMissingOnlyMoreThanUsualIsSure() {
        List<Spent> usual = everyWeekBefore(12, GROCERIES, "Corner Grocery", 5_000);
        List<Spent> more = new ArrayList<>(usual);
        more.add(spent(TO, GROCERIES, "Corner Grocery", 9_000));

        assertThat(SpendingSignals.week(TO, LONG_AGO, usual, false).sure()).isFalse();
        assertThat(SpendingSignals.week(TO, LONG_AGO, usual, true).sure()).isTrue();
        assertThat(SpendingSignals.week(TO, LONG_AGO, more, false).sure()).isTrue();
        assertThat(SpendingSignals.week(TO, Optional.empty(), more, false).sure()).as("no usual week").isFalse();
    }

    @Test
    void theCategoryFurthestAboveIsNamedAlsoWhenTheWeekAsAWholeIsBelow() {
        List<Spent> before = everyWeekBefore(12, GROCERIES, "Corner Grocery", 10_000);
        before.addAll(everyWeekBefore(12, OUT, "Example Gym", 1_000));

        Week week = week(before, spent(TO, OUT, "Example Gym", 3_000), spent(TO, OUT, "Example Telecom", 500));

        assertThat(week.level()).contains(Level.LESS);
        assertThat(week.above()).contains(new Above(OUT, 2_500, Optional.of("Example Gym")));
    }

    @Test
    void noCategoryIsNamedWhenItIsLessThanTenEuroAboveOrThePaymentsHaveNoCategory() {
        assertThat(week(List.of(), spent(TO, OUT, "Example Gym", 999)).above()).isEmpty();
        assertThat(week(List.of(), spent(TO, OUT, "Example Gym", 1_000)).above()).isPresent();
        assertThat(week(List.of(), spent(TO, null, "Example Gym", 50_000)).above()).isEmpty();
    }

    @Test
    void aCounterpartyIsNamedOnlyWhenItHasANameAndDidAtLeastHalfOfIt() {
        assertThat(week(List.of(), spent(TO, OUT, "", 5_000)).above()).contains(new Above(OUT, 5_000, Optional.empty()));
        assertThat(week(List.of(), spent(TO, OUT, "Corner Grocery", 2_000), spent(TO, OUT, "Example Gym", 2_000), spent(TO, OUT, "Example Telecom", 2_000)).above())
                .contains(new Above(OUT, 6_000, Optional.empty()));
        assertThat(week(List.of(), spent(TO, OUT, "Corner Grocery", 3_000), spent(TO, OUT, "Example Gym", 2_000), spent(TO, OUT, "Example Telecom", 1_000)).above())
                .contains(new Above(OUT, 6_000, Optional.of("Corner Grocery")));
    }

    @Test
    void moneyBackLowersTheWeek() {
        Week week = week(List.of(), spent(TO, OUT, "Example Gym", 5_000), spent(TO, OUT, "Example Gym", -4_500));

        assertThat(week.spentCents()).isEqualTo(500);
        assertThat(week.above()).isEmpty();
    }

    // ----- a category that runs high

    private static MonthlyReview.Spending soFar(boolean archived, long spent, long usual) {
        MonthlyReview.Line line = new MonthlyReview.Line(OUT, "Going out", archived, spent, OptionalLong.of(usual), OptionalLong.of(spent - usual));
        MonthlyReview.Line none = new MonthlyReview.Line(null, "", false, 0, OptionalLong.of(0), OptionalLong.of(0));
        return new MonthlyReview.Spending(6, List.of(line), none, spent, OptionalLong.of(usual), OptionalLong.of(spent - usual));
    }

    private static List<High> high(long spent, long usual, long usualMonth, int payments, int months) {
        return SpendingSignals.high(soFar(false, spent, usual), Map.of(OUT, usualMonth), Map.of(OUT, new Use(payments, months)), Sensitivity.NORMAL);
    }

    @Test
    void aCategoryRunsHighFromHalfMoreThanUsualAndThirtyEuroAbove() {
        assertThat(high(15_000, 10_000, 20_000, 3, 3)).containsExactly(new High(OUT, "Going out", 15_000, 10_000));
        assertThat(high(14_999, 10_000, 20_000, 3, 3)).as("just under half more").isEmpty();
        assertThat(high(5_000, 2_000, 4_000, 3, 3)).hasSize(1);
        assertThat(high(4_999, 2_000, 4_000, 3, 3)).as("just under thirty euro").isEmpty();
        assertThat(high(5_000, 10_000, 20_000, 3, 3)).as("below the usual").isEmpty();
    }

    @Test
    void earlyInTheMonthItMustAlsoBeAFifthOfAWholeUsualMonthAbove() {
        assertThat(high(10_000, 2_000, 40_000, 3, 3)).hasSize(1);
        assertThat(high(9_999, 2_000, 40_000, 3, 3)).isEmpty();
    }

    @Test
    void oneLargePaymentANewCategoryOrAnArchivedOneDoesNotRunHigh() {
        assertThat(high(50_000, 2_000, 4_000, 2, 12)).isEmpty();
        assertThat(high(50_000, 2_000, 4_000, 9, 2)).isEmpty();
        assertThat(SpendingSignals.high(soFar(true, 50_000, 2_000), Map.of(OUT, 4_000L), Map.of(OUT, new Use(9, 9)), Sensitivity.NORMAL)).isEmpty();
        assertThat(SpendingSignals.high(soFar(false, 50_000, 2_000), Map.of(), Map.of(), Sensitivity.NORMAL)).isEmpty();
    }

    @Test
    void theOwnerCanBeWarnedLessOftenOrSooner() {
        assertThat(high(Sensitivity.FEWER, 12_000, 6_000, 12_000, 4)).as("twice the usual").hasSize(1);
        assertThat(high(Sensitivity.FEWER, 11_999, 6_000, 12_000, 4)).isEmpty();
        assertThat(high(Sensitivity.FEWER, 19_000, 10_000, 20_000, 4)).as("not twice").isEmpty();
        assertThat(high(Sensitivity.FEWER, 12_000, 6_000, 12_000, 3)).as("three payments").isEmpty();
        assertThat(high(Sensitivity.MORE, 7_500, 6_000, 12_000, 2)).as("a quarter more").hasSize(1);
        assertThat(high(Sensitivity.MORE, 7_499, 6_000, 12_000, 2)).isEmpty();
        assertThat(high(Sensitivity.MORE, 12_499, 10_000, 20_000, 2)).as("not a quarter").isEmpty();
        assertThat(high(Sensitivity.MORE, 12_000, 6_000, 12_000, 1)).as("one payment").isEmpty();
        assertThat(Sensitivity.of("more")).contains(Sensitivity.MORE);
        assertThat(Sensitivity.of("MORE")).isEmpty();
    }

    private static List<High> high(Sensitivity sensitivity, long spent, long usual, long usualMonth, int payments) {
        return SpendingSignals.high(soFar(false, spent, usual), Map.of(OUT, usualMonth), Map.of(OUT, new Use(payments, 3)), sensitivity);
    }

    @Test
    void withoutEarlierMonthsNothingRunsHigh() {
        MonthlyReview.Line line = new MonthlyReview.Line(OUT, "Going out", false, 50_000, OptionalLong.empty(), OptionalLong.empty());
        MonthlyReview.Spending first = new MonthlyReview.Spending(0, List.of(line), line, 50_000, OptionalLong.empty(), OptionalLong.empty());

        assertThat(SpendingSignals.high(first, Map.of(), Map.of(OUT, new Use(9, 9)), Sensitivity.NORMAL)).isEmpty();
    }
}
