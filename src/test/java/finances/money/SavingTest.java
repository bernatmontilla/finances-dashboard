package finances.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** The savings goal rules in whole cents, with no database and no web layer. */
class SavingTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 6, 15);

    @Test
    void progressIsNeverBelowZeroAndStillNeededNeverBelowZero() {
        assertThat(Saving.progress(-5_00)).isZero();
        assertThat(Saving.progress(50_000)).isEqualTo(50_000);
        assertThat(Saving.stillNeeded(100_000, 50_000)).isEqualTo(50_000);
        assertThat(Saving.stillNeeded(100_000, 100_000)).isZero();
        assertThat(Saving.stillNeeded(100_000, 150_000)).isZero();
    }

    @Test
    void thePercentIsWholeAndTruncated() {
        assertThat(Saving.percent(100_000, 50_000)).hasValue(50);
        assertThat(Saving.percent(300, 100)).hasValue(33);
        assertThat(Saving.percent(100_000, 150_000)).hasValue(150);
        assertThat(Saving.percent(100_000, 0)).hasValue(0);
    }

    @Test
    void thePercentIsLeftOutWhenTheProductDoesNotFit() {
        assertThat(Saving.percent(1, Long.MAX_VALUE / 50)).isEmpty();
        assertThat(Saving.percent(1, Long.MAX_VALUE / 100)).isEmpty(); // fits a long but not an int
    }

    @Test
    void theMonthlyAmountIsTheStillNeededOverTheWholeMonthsLeftRoundedUp() {
        // 500.00 of 1,000.00 with the target seven whole months ahead: 71.43
        assertThat(Saving.monthly(50_000, TODAY, TODAY.plusMonths(7))).hasValue(7_143);
        // a started month counts as one
        assertThat(Saving.monthly(50_000, TODAY, TODAY.plusMonths(7).plusDays(1))).hasValue(6_250);
        // the date is tomorrow: all of it
        assertThat(Saving.monthly(50_000, TODAY, TODAY.plusDays(1))).hasValue(50_000);
    }

    @Test
    void noMonthlyAmountWithoutADateAfterTodayOrWithNothingStillNeeded() {
        assertThat(Saving.monthly(50_000, TODAY, null)).isEmpty();
        assertThat(Saving.monthly(50_000, TODAY, TODAY)).isEmpty();
        assertThat(Saving.monthly(50_000, TODAY, TODAY.minusDays(1))).isEmpty();
        assertThat(Saving.monthly(0, TODAY, TODAY.plusMonths(3))).isEmpty();
    }

    @Test
    void aGoalIsPastItsDateOnlyAfterTheDay() {
        assertThat(Saving.pastDate(null, TODAY)).isFalse();
        assertThat(Saving.pastDate(TODAY, TODAY)).isFalse();
        assertThat(Saving.pastDate(TODAY.minusDays(1), TODAY)).isTrue();
    }

    @Test
    void underWaterShortfallAndUnassignedFollowTheBalance() {
        long assigned = Saving.assigned(50_000, 60_000); // 1,100.00
        assertThat(assigned).isEqualTo(110_000);
        assertThat(Saving.underWater(123_456, assigned)).isFalse();
        assertThat(Saving.unassigned(123_456, assigned)).isEqualTo(13_456);
        assertThat(Saving.shortfall(123_456, assigned)).isZero();

        assertThat(Saving.underWater(100_000, assigned)).isTrue();
        assertThat(Saving.shortfall(100_000, assigned)).isEqualTo(10_000);
        assertThat(Saving.unassigned(100_000, assigned)).isZero();

        assertThat(Saving.underWater(110_000, assigned)).isFalse();
        assertThat(Saving.unassigned(110_000, assigned)).isZero();
    }

    @Test
    void aNegativeBalanceHoldsNothingAndNothingAssignedIsNeverUnderWater() {
        assertThat(Saving.underWater(-1_000, 0)).isFalse();
        assertThat(Saving.shortfall(-1_000, 0)).isZero();
        assertThat(Saving.unassigned(-1_000, 0)).isZero();
        assertThat(Saving.underWater(-1_000, 50_000)).isTrue();
        assertThat(Saving.shortfall(-1_000, 50_000)).isEqualTo(50_000);
    }

    @Test
    void theAssignedTotalIsRefusedNotWrappedWhenItDoesNotFit() {
        assertThatThrownBy(() -> Saving.assigned(Long.MAX_VALUE, 1)).isInstanceOf(ArithmeticException.class);
    }
}
