package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.BalanceSeries;
import finances.money.BalanceSeries.DayValue;
import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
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

    private static Segment segment(int from, int to, long cents) {
        return new Segment(List.of(new Step(START.plusDays(from), START.plusDays(to), cents)));
    }

    private static Segment steps(int a, int b, int c, long first, long second) {
        return new Segment(List.of(new Step(START.plusDays(a), START.plusDays(b), first), new Step(START.plusDays(b), START.plusDays(c), second)));
    }

    @Test
    void everyChangeOfTheValueIsARowOfTheDetailsTable() {
        LineChart chart = chart(10_000, 30_000, 20_000);

        assertThat(chart.points()).extracting(LineChart.Point::x).containsExactly(0, 10, 20);
        assertThat(chart.points()).extracting(LineChart.Point::value).containsExactly("€100.00", "€300.00", "€200.00");
        assertThat(chart.points()).extracting(LineChart.Point::date).containsExactly("2025-01-01", "2025-01-11", "2025-01-21");
        assertThat(chart.points()).extracting(LineChart.Point::putIn).containsOnlyNulls();
    }

    @Test
    void aBreakIsARowWithoutAValueNeverZero() {
        LineChart chart = LineChart.of(List.of(segment(0, 5, 10_000), segment(20, 30, 20_000)), false).orElseThrow();

        assertThat(chart.points()).extracting(LineChart.Point::x).containsExactly(0, 6, 20);
        assertThat(chart.points()).extracting(LineChart.Point::value).containsExactly("€100.00", null, "€200.00");
    }

    @Test
    void theAmountPutInHasItsOwnRowsAndIsEmptyBeforeItStarts() {
        LineChart chart = LineChart.of(List.of(steps(0, 10, 30, 10_000, 15_000)), List.of(segment(10, 30, 8_000)), false).orElseThrow();

        assertThat(chart.points()).extracting(LineChart.Point::x).containsExactly(0, 10);
        assertThat(chart.points()).extracting(LineChart.Point::value).containsExactly("€100.00", "€150.00");
        assertThat(chart.points()).extracting(LineChart.Point::putIn).containsExactly(null, "€80.00");
    }

    @Test
    void aValueThatNeverChangesIsOneRow() {
        LineChart chart = LineChart.of(List.of(segment(0, 30, 12_345)), false).orElseThrow();

        assertThat(chart.points()).hasSize(1);
    }

    @Test
    void withoutAPutInLineTheTwoWaysToBuildAChartAgree() {
        List<Segment> segments = List.of(steps(0, 10, 30, 10_000, 15_000));

        assertThat(LineChart.of(segments, false)).isEqualTo(LineChart.of(segments, List.of(), false));
    }

    @Test
    void aValueLineThatStoppedTheDayBeforeThePutInLineEndsHasABreakRowOnThatDay() {
        LineChart chart = LineChart.of(List.of(segment(0, 29, 10_000)), List.of(segment(0, 30, 8_000)), false).orElseThrow();

        assertThat(chart.points()).extracting(LineChart.Point::x).containsExactly(0, 30);
        assertThat(chart.points()).extracting(LineChart.Point::value).containsExactly("€100.00", null);
    }

    @Test
    void aChartWithoutAMarkIsTheSameAsBefore() {
        List<Segment> segments = List.of(segment(0, 30, 12_345));
        assertThat(LineChart.of(segments, false).orElseThrow().mark()).isNull();
        assertThat(LineChart.of(segments, false).orElseThrow().hasMark()).isFalse();
    }

    @Test
    void aMarkIsOnTheSameScaleAsTheLine() {
        List<Segment> segments = List.of(steps(0, 10, 30, 10_000, 5_000));
        LineChart chart = LineChart.of(segments, false, START.plusDays(10), 5_000).orElseThrow();
        assertThat(chart.mark().x()).as("the day counted from the first day").isEqualTo(10);
        assertThat(chart.mark().y()).as("the lowest value is at the bottom").isEqualTo(100);
        assertThat(chart.mark().date()).isEqualTo(START.plusDays(10).toString());
        assertThat(chart.mark().amount()).isEqualTo("€50.00");
        assertThat(chart.mark().negative()).isFalse();
        assertThat(chart.paths()).isEqualTo(LineChart.of(segments, false).orElseThrow().paths());

        LineChart flat = LineChart.of(List.of(segment(0, 30, 12_345)), false, START.plusDays(3), 12_345).orElseThrow();
        assertThat(flat.mark().y()).as("no range: the middle").isEqualTo(LineChart.MIDDLE);

        assertThat(LineChart.of(List.of(segment(0, 30, -100)), false, START.plusDays(3), -100).orElseThrow().mark().negative()).isTrue();
    }
}
