package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.BalanceSeries;
import finances.money.BalanceSeries.DayValue;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The drawing of a step line, without Spring. */
class LineChartTest {

    private static final LocalDate START = LocalDate.of(2025, 1, 1);

    private static LineChart chart(long... cents) {
        List<DayValue> values = new ArrayList<>();
        for (int i = 0; i < cents.length; i++) {
            values.add(new DayValue(START.plusDays(i * 10L), cents[i]));
        }
        return LineChart.of(BalanceSeries.of(values, START.plusDays(cents.length * 10L), 14), false).orElseThrow();
    }

    private static List<Integer> ys(LineChart chart) {
        List<Integer> ys = new ArrayList<>();
        Matcher m = Pattern.compile("[M ]\\d+ (\\d+)|V(\\d+)").matcher(String.join("", chart.paths()));
        while (m.find()) {
            ys.add(Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2)));
        }
        return ys;
    }

    @Test
    void theHighestValueIsAtTheTopAndTheLowestAtTheBottom() {
        LineChart chart = chart(10_000, 30_000, 20_000);

        assertThat(chart.paths()).hasSize(1);
        assertThat(ys(chart)).containsExactly(100, 0, 50);
        assertThat(chart.lowest()).isEqualTo("€100.00");
        assertThat(chart.highest()).isEqualTo("€300.00");
        assertThat(chart.first()).isEqualTo("2025-01-01");
    }

    @Test
    void valuesThatNeverChangeSitInTheMiddleWithoutAZeroLine() {
        LineChart chart = chart(12_345, 12_345);

        assertThat(ys(chart)).containsOnly(50);
        assertThat(chart.hasZeroLine()).isFalse();
    }

    @Test
    void aZeroLineIsDrawnOnlyWhenTheValuesCrossZero() {
        LineChart crossing = chart(-5_000, 10_000);
        assertThat(crossing.hasZeroLine()).isTrue();
        assertThat(crossing.zeroY()).isEqualTo(66); // 10_000 of a range of 15_000, rounded down

        assertThat(chart(1_000, 10_000).hasZeroLine()).isFalse();
    }

    @Test
    void aGapIsABreakBetweenTwoPathsAndNeverAZero() {
        List<DayValue> values = List.of(new DayValue(START, 10_000), new DayValue(START.plusDays(100), 20_000));
        LineChart chart = LineChart.of(BalanceSeries.of(values, START.plusDays(100), 14), false).orElseThrow();

        assertThat(chart.paths()).hasSize(2);
        assertThat(chart.hasZeroLine()).isFalse();
        assertThat(chart.width()).isEqualTo(100);
    }

    @Test
    void amountsNearTheLargestOnesNeitherOverflowNorWrap() {
        long big = Long.MAX_VALUE / 100;
        LineChart chart = chart(-big, big, 0);

        assertThat(ys(chart)).containsExactly(100, 0, 50);
        assertThat(chart.zeroY()).isEqualTo(50);

        // A range that does not fit a long is refused, not drawn wrong.
        List<DayValue> huge = List.of(new DayValue(START, Long.MAX_VALUE - 1), new DayValue(START.plusDays(1), -(Long.MAX_VALUE - 1)));
        assertThat(LineChart.of(BalanceSeries.of(huge, START.plusDays(1), 14), false)).isEmpty();
    }

    @Test
    void twoYearsOfDailyValuesGiveAtMostOneXPerDayAndNothingElseInTheMarkup() {
        List<DayValue> values = new ArrayList<>();
        for (int i = 0; i < 730; i++) {
            values.add(new DayValue(START.plusDays(i), 100_000 + (i * 37L) % 5_000));
        }
        LineChart chart = LineChart.of(BalanceSeries.of(values, START.plusDays(729), 14), false).orElseThrow();

        assertThat(chart.width()).isEqualTo(729);
        List<Integer> xs = new ArrayList<>();
        Matcher m = Pattern.compile("[MH](\\d+)").matcher(chart.paths().getFirst());
        while (m.find()) {
            xs.add(Integer.parseInt(m.group(1)));
        }
        assertThat(xs.stream().distinct().count()).isLessThanOrEqualTo(730);
        String all = String.join(" ", chart.paths()) + chart.viewBox();
        assertThat(all).doesNotContain("style=").doesNotContain("<script").doesNotContain("http");
        assertThat(all).matches("[MHV0-9 ]+");
    }

    @Test
    void nothingToDrawGivesNoChart() {
        assertThat(LineChart.of(List.of(), false)).isEmpty();
    }

    @Test
    void aSecondLineIsDrawnOnTheSameScaleAndItsExtremesCountForTheScale() {
        List<DayValue> values = List.of(new DayValue(START.plusDays(10), 10_000), new DayValue(START.plusDays(20), 20_000));
        var valueSegments = BalanceSeries.of(values, START.plusDays(30), 14);
        var putIn = finances.money.PutInSeries.of(List.of(new finances.money.InvestmentResult.Flow(START, 40_000)), START.plusDays(30)).stream()
                .toList();

        LineChart chart = LineChart.of(valueSegments, putIn, false).orElseThrow();

        assertThat(chart.hasPutIn()).isTrue();
        assertThat(chart.putInPaths()).hasSize(1);
        assertThat(chart.first()).isEqualTo("2025-01-01"); // the put-in line starts before the first value
        assertThat(chart.width()).isEqualTo(30);
        assertThat(chart.highest()).isEqualTo("€400.00");
        assertThat(chart.lowest()).isEqualTo("€100.00");
        assertThat(chart.putInPaths().get(0)).isEqualTo("M0 0H30"); // the highest figure is at the top
        assertThat(chart.paths().get(0)).startsWith("M10 100");
    }

    @Test
    void withoutASecondLineTheChartIsTheOneItWas() {
        List<DayValue> values = List.of(new DayValue(START, 10_000), new DayValue(START.plusDays(10), 20_000));
        var segments = BalanceSeries.of(values, START.plusDays(15), 14);

        assertThat(LineChart.of(segments, false).orElseThrow()).isEqualTo(LineChart.of(segments, List.of(), false).orElseThrow());
        assertThat(LineChart.of(segments, false).orElseThrow().hasPutIn()).isFalse();
    }
}
