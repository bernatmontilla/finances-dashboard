package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.categories.BudgetProgress.Pace;
import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

/** The arithmetic of a budget: whole cents, no web layer, no database. Fictional amounts only. */
class BudgetProgressTest {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11); // 30 days
    private static final LocalDate THE_10TH = LocalDate.of(2026, 11, 10);
    private static final LocalDate THE_25TH = LocalDate.of(2026, 11, 25);
    private static final long LIMIT = 40000;

    private static BudgetProgress on(long spent, LocalDate today) {
        return BudgetProgress.of(spent, LIMIT, 80, NOVEMBER, today);
    }

    @Test
    void whatIsLeftIsTheLimitMinusWhatWasSpentAndMayBeNegative() {
        assertThat(on(10000, THE_10TH).leftCents()).isEqualTo(30000);
        assertThat(on(40000, THE_10TH).leftCents()).isZero();
        assertThat(on(40001, THE_10TH).leftCents()).isEqualTo(-1);
        assertThat(on(-1234, THE_10TH).leftCents()).as("a refund can lift it above the limit").isEqualTo(41234);
    }

    @Test
    void overStartsAboveTheLimitNotAtIt() {
        assertThat(on(40000, THE_25TH).over()).isFalse();
        assertThat(on(40001, THE_25TH).over()).isTrue();
    }

    @Test
    void nearStartsAtThePercentExactlyAndEndsAtTheLimit() {
        assertThat(on(31999, THE_25TH).near()).isFalse();
        assertThat(on(32000, THE_25TH).near()).isTrue();
        assertThat(on(40000, THE_25TH).near()).as("at the limit: near, not over").isTrue();
        assertThat(on(40001, THE_25TH).near()).as("over is not also near").isFalse();
    }

    @Test
    void aHigherNearPercentMovesTheLine() {
        assertThat(BudgetProgress.of(32000, LIMIT, 90, NOVEMBER, THE_25TH).near()).isFalse();
        assertThat(BudgetProgress.of(36000, LIMIT, 90, NOVEMBER, THE_25TH).near()).isTrue();
        assertThat(BudgetProgress.of(40000, LIMIT, 100, NOVEMBER, THE_25TH).near()).isTrue();
        assertThat(BudgetProgress.of(39999, LIMIT, 100, NOVEMBER, THE_25TH).near()).isFalse();
    }

    @Test
    void spendingBelowZeroIsNeitherNearNorOver() {
        BudgetProgress progress = on(-500, THE_10TH);
        assertThat(progress.near()).isFalse();
        assertThat(progress.over()).isFalse();
        assertThat(progress.percent()).isZero();
        assertThat(progress.pace()).isEqualTo(Pace.ON_TRACK);
    }

    @Test
    void onTheTenthOfAThirtyDayMonthTheLineOfThePaceIsAThirdOfTheLimit() {
        assertThat(on(10000, THE_10TH).pace()).isEqualTo(Pace.ON_TRACK);
        assertThat(on(14000, THE_10TH).pace()).isEqualTo(Pace.AHEAD);
    }

    @Test
    void thePaceIsDecidedWithIntegersAtTheBoundary() {
        // 400.00 x 10 / 30 is 133.33 and a third: with integers the test is spent x 30 <= limit x 10.
        assertThat(on(13333, THE_10TH).pace()).as("133.33 x 30 = 399990 <= 400000").isEqualTo(Pace.ON_TRACK);
        assertThat(on(13334, THE_10TH).pace()).as("133.34 x 30 = 400020 > 400000").isEqualTo(Pace.AHEAD);
        // A limit where the line falls on a whole cent: 300.00 x 10 / 30 = 100.00 exactly, and equality is on track.
        assertThat(BudgetProgress.of(10000, 30000, 80, NOVEMBER, THE_10TH).pace()).isEqualTo(Pace.ON_TRACK);
        assertThat(BudgetProgress.of(10001, 30000, 80, NOVEMBER, THE_10TH).pace()).isEqualTo(Pace.AHEAD);
    }

    @Test
    void paceUsesTheLengthOfTheMonth() {
        YearMonth february = YearMonth.of(2027, 2); // 28 days
        LocalDate fourteenth = LocalDate.of(2027, 2, 14);
        assertThat(BudgetProgress.of(20000, 40000, 80, february, fourteenth).pace()).isEqualTo(Pace.ON_TRACK);
        assertThat(BudgetProgress.of(20001, 40000, 80, february, fourteenth).pace()).isEqualTo(Pace.AHEAD);
    }

    @Test
    void aPastMonthHasNoPaceAndStillSaysOverOrUnder() {
        YearMonth october = YearMonth.of(2026, 10);
        BudgetProgress under = BudgetProgress.of(38000, LIMIT, 80, october, THE_10TH);
        BudgetProgress over = BudgetProgress.of(41000, LIMIT, 80, october, THE_10TH);
        assertThat(under.pace()).isEqualTo(Pace.NONE);
        assertThat(under.over()).isFalse();
        assertThat(under.leftCents()).isEqualTo(2000);
        assertThat(over.pace()).isEqualTo(Pace.NONE);
        assertThat(over.over()).isTrue();
        assertThat(over.leftCents()).isEqualTo(-1000);
    }

    @Test
    void thePercentIsOnlyForDisplayAndRoundsDown() {
        assertThat(on(38000, THE_25TH).percent()).isEqualTo(95);
        assertThat(on(39999, THE_25TH).percent()).isEqualTo(99);
        assertThat(on(40000, THE_25TH).percent()).isEqualTo(100);
        assertThat(on(60000, THE_25TH).percent()).isEqualTo(150);
        assertThat(on(0, THE_25TH).percent()).isZero();
    }

    @Test
    void aLimitThatIsNotPositiveIsNotABudget() {
        assertThatThrownBy(() -> BudgetProgress.of(1, 0, 80, NOVEMBER, THE_10TH)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BudgetProgress.of(1, -5, 80, NOVEMBER, THE_10TH)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hugeAmountsFailLoudlyInsteadOfWrappingAround() {
        assertThatThrownBy(() -> BudgetProgress.of(Long.MAX_VALUE / 2, LIMIT, 80, NOVEMBER, THE_25TH)).isInstanceOf(ArithmeticException.class);
    }

    // ----- issue #194: fixed costs still to come this month are committed

    private static BudgetProgress committed(long spent, long committed, long limit, LocalDate today) {
        return BudgetProgress.of(spent, committed, limit, 80, NOVEMBER, today);
    }

    @Test
    void committedLowersWhatIsLeft() {
        BudgetProgress progress = committed(5000, 2500, 10000, THE_10TH);
        assertThat(progress.leftCents()).isEqualTo(2500);
        assertThat(progress.committedCents()).isEqualTo(2500);
        assertThat(progress.spentCents()).isEqualTo(5000);
        assertThat(progress.near()).isFalse();
        assertThat(progress.over()).isFalse();
    }

    @Test
    void committedCountsTowardsNearAndOverAtTheExactCent() {
        assertThat(committed(5000, 5000, 10000, THE_10TH).leftCents()).isZero();
        assertThat(committed(5000, 5000, 10000, THE_10TH).near()).as("spent plus committed at the limit is near").isTrue();
        assertThat(committed(5000, 5000, 10000, THE_10TH).over()).isFalse();
        BudgetProgress over = committed(5000, 5001, 10000, THE_10TH);
        assertThat(over.over()).isTrue();
        assertThat(over.near()).isFalse();
        assertThat(over.leftCents()).isEqualTo(-1);
        assertThat(committed(5000, 3000, 10000, THE_10TH).near()).as("80 percent exactly").isTrue();
        assertThat(committed(5000, 2999, 10000, THE_10TH).near()).isFalse();
    }

    @Test
    void paceAndPercentStayOnWhatWasSpentOnly() {
        BudgetProgress with = committed(3000, 6000, 10000, THE_10TH);
        BudgetProgress without = BudgetProgress.of(3000, 10000, 80, NOVEMBER, THE_10TH);
        assertThat(with.pace()).isEqualTo(without.pace());
        assertThat(with.percent()).isEqualTo(without.percent()).isEqualTo(30);
    }

    @Test
    void theFiveArgumentFormIsTheOneWithNothingCommitted() {
        assertThat(BudgetProgress.of(5000, 10000, 80, NOVEMBER, THE_10TH)).isEqualTo(committed(5000, 0, 10000, THE_10TH));
    }

    @Test
    void whatIsCommittedIsNeverNegative() {
        assertThatThrownBy(() -> committed(5000, -1, 10000, THE_10TH)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMonthMarkIsTheShareOfTheMonthGoneRoundedDownAndNothingForAnotherMonth() {
        assertThat(BudgetProgress.monthElapsedPercent(YearMonth.of(2026, 12), LocalDate.of(2026, 12, 1))).as("1 of 31 days").isEqualTo(3);
        assertThat(BudgetProgress.monthElapsedPercent(YearMonth.of(2026, 12), LocalDate.of(2026, 12, 31))).isEqualTo(100);
        assertThat(BudgetProgress.monthElapsedPercent(NOVEMBER, LocalDate.of(2026, 11, 15))).isEqualTo(50);
        assertThat(BudgetProgress.monthElapsedPercent(NOVEMBER, LocalDate.of(2026, 12, 2))).as("a month that is over").isEqualTo(-1);
        assertThat(BudgetProgress.monthElapsedPercent(YearMonth.of(2026, 12), THE_10TH)).as("a month that has not begun").isEqualTo(-1);
    }

    // ----- issue #416: the bar draws spent and committed together

    @Test
    void theBarIsDrawnAsSpentPlusCommittedInWholePercentRoundedDown() {
        assertThat(committed(10000, 2500, 40000, THE_10TH).drawnPercent()).isEqualTo(31);
        assertThat(committed(-1000, 2500, 40000, THE_10TH).drawnPercent()).as("a refund draws nothing below zero").isEqualTo(6);
        assertThat(committed(0, 0, 40000, THE_10TH).drawnPercent()).isZero();
        assertThat(committed(13000, 2500, 12000, THE_10TH).drawnPercent()).as("not capped here; the view caps it").isEqualTo(129);
    }

    @Test
    void drawingTheBarLeavesPercentAndPaceAlone() {
        BudgetProgress with = committed(10000, 2500, 40000, THE_10TH);
        assertThat(with.percent()).isEqualTo(25);
        assertThat(with.drawnPercent()).isEqualTo(31);
    }
}
