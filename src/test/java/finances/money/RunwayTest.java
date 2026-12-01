package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The rules of runway (issue #127) on plain values, without the web layer. Fictional amounts only. */
class RunwayTest {

    private static final YearMonth NOW = YearMonth.of(2027, 3);

    /** The same spending in each of the {@code months} months before {@link #NOW}. */
    private static Map<YearMonth, Long> every(long cents, int months) {
        Map<YearMonth, Long> spent = new HashMap<>();
        for (int back = 1; back <= months; back++) {
            spent.put(NOW.minusMonths(back), cents);
        }
        return spent;
    }

    @Test
    void theMonthsFigureIsRoundedDownToOneDecimal() {
        Runway.Result result = Runway.of(OptionalLong.of(1_000_000), every(123_456, 12), NOW, 12);
        assertThat(result.status()).isEqualTo(Runway.Status.OK);
        assertThat(result.averageCents()).isEqualTo(123_456);
        assertThat(result.tenths()).isEqualTo(81);
        assertThat(result.monthsText()).isEqualTo("8.1");
    }

    @Test
    void withInvestmentsAddedTheFigureGrows() {
        assertThat(Runway.of(OptionalLong.of(1_500_000), every(123_456, 12), NOW, 12).monthsText()).isEqualTo("12.1");
    }

    @Test
    void aWholeNumberOfMonthsIsExact() {
        assertThat(Runway.of(OptionalLong.of(1_200_000), every(100_000, 12), NOW, 12).monthsText()).isEqualTo("12.0");
    }

    @Test
    void theAverageIsOverTheMonthsOfHistoryOnly() {
        Map<YearMonth, Long> spent = every(100_000, 5);
        spent.put(NOW.minusMonths(6), 999_999_999L); // before the history started: never asked for
        Runway.Result result = Runway.of(OptionalLong.of(500_000), spent, NOW, 5);
        assertThat(result.months()).isEqualTo(5);
        assertThat(result.averageCents()).isEqualTo(100_000);
        assertThat(result.monthsText()).isEqualTo("5.0");
    }

    @Test
    void theCurrentMonthIsNeverCounted() {
        Map<YearMonth, Long> spent = every(100_000, 12);
        spent.put(NOW, 5_000_000L);
        assertThat(Runway.of(OptionalLong.of(1_200_000), spent, NOW, 12).monthsText()).isEqualTo("12.0");
    }

    @Test
    void aMonthWithoutSpendingCountsAsZero() {
        Map<YearMonth, Long> spent = new HashMap<>();
        spent.put(NOW.minusMonths(1), 200_000L);
        Runway.Result result = Runway.of(OptionalLong.of(1_000_000), spent, NOW, 2);
        assertThat(result.averageCents()).isEqualTo(100_000);
        assertThat(result.monthsText()).isEqualTo("10.0");
    }

    @Test
    void noMonthsOfHistoryGivesNoFigure() {
        assertThat(Runway.of(OptionalLong.of(1_000_000), every(100_000, 12), NOW, 0).status()).isEqualTo(Runway.Status.NO_HISTORY);
    }

    @Test
    void anAverageOfZeroOrBelowGivesNoFigure() {
        assertThat(Runway.of(OptionalLong.of(1_000_000), Map.of(), NOW, 12).status()).isEqualTo(Runway.Status.NO_SPENDING);
        assertThat(Runway.of(OptionalLong.of(1_000_000), every(-5_000, 12), NOW, 12).status()).isEqualTo(Runway.Status.NO_SPENDING);
    }

    @Test
    void savingsOfZeroOrBelowGiveZeroMonths() {
        assertThat(Runway.of(OptionalLong.of(0), every(100_000, 12), NOW, 12).monthsText()).isEqualTo("0.0");
        Runway.Result below = Runway.of(OptionalLong.of(-50_000), every(100_000, 12), NOW, 12);
        assertThat(below.status()).isEqualTo(Runway.Status.OK);
        assertThat(below.monthsText()).isEqualTo("0.0");
    }

    @Test
    void anUnknownBalanceIsNeverZero() {
        assertThat(Runway.of(OptionalLong.empty(), every(100_000, 12), NOW, 12).status()).isEqualTo(Runway.Status.UNKNOWN_BALANCE);
    }

    @Test
    void overflowGivesTooLargeAndNeverAWrappedNumber() {
        assertThat(Runway.of(OptionalLong.of(Long.MAX_VALUE), every(100_000, 12), NOW, 12).status()).isEqualTo(Runway.Status.TOO_LARGE);
        assertThat(Runway.of(OptionalLong.of(1_000), every(Long.MAX_VALUE / 2, 12), NOW, 12).status()).isEqualTo(Runway.Status.TOO_LARGE);
    }

    @Test
    void monthlyTotalsAddAllCategoriesAndNoCategory() {
        Map<Long, Long> categories = new HashMap<>();
        categories.put(1L, 12_345L);
        categories.put(2L, -1_234L); // a refund lowers the month
        categories.put(null, 100_00L);
        Map<YearMonth, Long> totals = Runway.monthlyTotals(Map.of(NOW, categories));
        assertThat(totals).containsEntry(NOW, 21_111L);
    }
}
