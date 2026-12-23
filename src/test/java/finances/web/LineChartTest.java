package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.BalanceSeries;
import finances.money.BalanceSeries.DayValue;
import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The drawing of a step line, without Spring. */
class LineChartTest {

    private static final LocalDate START = LocalDate.of(2025, 1, 1);
    private static final DateTimeFormatter LONG = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    private static String longDate(LocalDate date) {
        return date.format(LONG);
    }

    private static LineChart chart(long... cents) {
        List<DayValue> values = new ArrayList<>();
        for (int i = 0; i < cents.length; i++) {
            values.add(new DayValue(START.plusDays(i * 10L), cents[i]));
        }
        return LineChart.of(BalanceSeries.of(values, START.plusDays(cents.length * 10L), 14), false).orElseThrow();
    }

    @Test
    void theScaleNamesTheTopAndTheBottomOfThePictureAlsoWhenTheSecondLineSetsThem() {
        LineChart one = chart(10_000, 30_000, 20_000);
        assertThat(one.hasScale()).isTrue();
        assertThat(one.scaleTop()).isEqualTo("€300.00");
        assertThat(one.scaleBottom()).isEqualTo("€100.00");
        List<Segment> line = List.of(new Segment(List.of(new Step(START, START.plusDays(9), 20_000))));
        List<Segment> putIn = List.of(new Segment(List.of(new Step(START, START.plusDays(9), 5_000))));
        LineChart two = LineChart.of(line, putIn, false).orElseThrow();
        assertThat(two.scaleTop()).isEqualTo("€200.00");
        assertThat(two.scaleBottom()).as("the dashed line is the lowest drawn").isEqualTo("€50.00");
        assertThat(two.lowest()).as("the caption still speaks of the solid line only (issue #707)").isEqualTo("€200.00");
    }

    @Test
    void aLineThatNeverChangesHasNoScale() {
        assertThat(chart(10_000, 10_000).hasScale()).isFalse();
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
        assertThat(chart.first()).isEqualTo("1 January 2025");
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
        assertThat(chart.first()).isEqualTo("1 January 2025"); // the put-in line starts before the first value
        assertThat(chart.width()).isEqualTo(30);
        assertThat(chart.highest()).as("the caption describes the solid line only (issue #707)").isEqualTo("€200.00");
        assertThat(chart.lowest()).isEqualTo("€100.00");
        assertThat(chart.putInPaths().get(0)).as("the scale still covers both lines").isEqualTo("M0 0H30"); // the highest figure is at the top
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
        assertThat(chart.points()).extracting(LineChart.Point::date).containsExactly("1 January 2025", "11 January 2025", "21 January 2025");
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

    // ----- a shorter table on a long history (issue #374)

    private static LineChart daily(int days) {
        List<DayValue> values = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            values.add(new DayValue(START.plusDays(i), 100_000 + i)); // a new value every day
        }
        return LineChart.of(BalanceSeries.of(values, START.plusDays(days - 1), 14), false).orElseThrow();
    }

    @Test
    void aHistoryOfOneYearOrLessKeepsEveryRow() {
        LineChart chart = daily(366);

        assertThat(chart.points()).hasSize(366);
        assertThat(chart.isThinned()).isFalse();
        assertThat(chart.thinnedBefore()).isNull();
    }

    @Test
    void beyondAYearTheOlderRowsAreOnePerMonthWithTheValueOnTheFirstDayAndTheLastYearKeepsEveryRow() {
        LineChart chart = daily(730);
        LocalDate last = START.plusDays(729);
        LocalDate cut = last.minusDays(366);

        assertThat(chart.isThinned()).isTrue();
        assertThat(chart.thinnedBefore()).isEqualTo(longDate(cut));
        List<LineChart.Point> older = chart.points().stream().filter(p -> LocalDate.parse(p.date(), LONG).isBefore(cut)).toList();
        List<LineChart.Point> recent = chart.points().stream().filter(p -> !LocalDate.parse(p.date(), LONG).isBefore(cut)).toList();
        assertThat(recent).as("a row for every day of the last year").hasSize(367);
        assertThat(older.size()).as("about one per month for the year before").isBetween(11, 14);
        assertThat(older).extracting(LineChart.Point::date).first().isEqualTo("1 January 2025");
        assertThat(older.get(1).date()).as("then the first of each month").isEqualTo("1 February 2025");
        assertThat(older.get(1).value()).as("the value that stood on that day, 31 days after the first value").isEqualTo("€1,000.31");
        assertThat(chart.points().size()).isLessThan(730);
    }

    @Test
    void aBreakInTheOlderYearsKeepsItsRowAndNeverBecomesAValue() {
        List<DayValue> values = new ArrayList<>();
        for (int i = 0; i < 800; i++) {
            if (i < 200 || i >= 230) { // no value for thirty days, longer than the days a value is trusted
                values.add(new DayValue(START.plusDays(i), 100_000 + i));
            }
        }

        LineChart chart = LineChart.of(BalanceSeries.of(values, START.plusDays(799), 14), false).orElseThrow();

        assertThat(chart.isThinned()).isTrue();
        assertThat(chart.points()).as("the break keeps its row in the older years").filteredOn(p -> p.value() == null).isNotEmpty();
        assertThat(chart.points().stream().filter(p -> p.value() == null).map(LineChart.Point::date).findFirst().orElseThrow())
                .isEqualTo(longDate(START.plusDays(214)));
        assertThat(chart.points()).as("and the day the value resumes, so the readout stops saying no balance there")
                .anySatisfy(p -> {
                    assertThat(p.date()).isEqualTo(longDate(START.plusDays(230)));
                    assertThat(p.value()).isNotNull();
                });
        assertThat(chart.points()).extracting(LineChart.Point::x).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void aLongFlatLineIsNotMadeLongerByTheThinning() {
        LineChart chart = LineChart.of(List.of(segment(0, 1_000, 12_345)), false).orElseThrow();

        assertThat(chart.points()).hasSize(1);
        assertThat(chart.isThinned()).isFalse();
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
        assertThat(chart.mark().date()).isEqualTo("11 January 2025");
        assertThat(chart.mark().amount()).isEqualTo("€50.00");
        assertThat(chart.mark().negative()).isFalse();
        assertThat(chart.paths()).isEqualTo(LineChart.of(segments, false).orElseThrow().paths());

        LineChart flat = LineChart.of(List.of(segment(0, 30, 12_345)), false, START.plusDays(3), 12_345).orElseThrow();
        assertThat(flat.mark().y()).as("no range: the middle").isEqualTo(LineChart.MIDDLE);

        assertThat(LineChart.of(List.of(segment(0, 30, -100)), false, START.plusDays(3), -100).orElseThrow().mark().negative()).isTrue();
    }

    @Test
    void aLineOfPlainNumbersIsFormattedByTheCallerAndNotAsMoney() {
        var segments = List.of(new BalanceSeries.Segment(List.of(new BalanceSeries.Step(START, START.plusDays(30), 81),
                new BalanceSeries.Step(START.plusDays(30), START.plusDays(60), 123))));

        LineChart chart = LineChart.ofNumbers(segments, tenths -> tenths / 10 + "." + tenths % 10).orElseThrow();

        assertThat(chart.lowest()).isEqualTo("8.1");
        assertThat(chart.highest()).isEqualTo("12.3");
        assertThat(chart.points()).extracting(LineChart.Point::value).containsExactly("8.1", "12.3");
        assertThat(chart.points()).extracting(LineChart.Point::value).noneMatch(value -> value.contains("€"));
        assertThat(chart.paths()).hasSize(1);
    }

    @Test
    void theAvailableAndReservedChartDrawsTheReservedAmountAsTheSecondLineOnTheSameScaleWithItsOwnKind() {
        List<DayValue> available = List.of(new DayValue(START, 1_000_000), new DayValue(START.plusDays(1), 900_000));
        List<DayValue> reserved = List.of(new DayValue(START, 20_000), new DayValue(START.plusDays(1), 120_000));

        LineChart chart = LineChart.ofAvailableAndReserved(BalanceSeries.of(available, START.plusDays(2), 1),
                BalanceSeries.of(reserved, START.plusDays(2), 1)).orElseThrow();

        assertThat(chart.secondIsReserved()).isTrue();
        assertThat(chart.secondIsReservedOfAvailable()).isTrue();
        assertThat(chart.hasPutIn()).isTrue();
        assertThat(chart.highest()).isEqualTo("€10,000.00");
        assertThat(chart.lowest()).as("the caption takes lowest and highest from the solid line only (issue #705)").isEqualTo("€9,000.00");
        assertThat(chart.points()).extracting(LineChart.Point::value, LineChart.Point::putIn)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("€10,000.00", "€200.00"),
                        org.assertj.core.groups.Tuple.tuple("€9,000.00", "€1,200.00"));
        assertThat(LineChart.ofGrossAndReserved(BalanceSeries.of(available, START.plusDays(2), 1), BalanceSeries.of(reserved, START.plusDays(2), 1))
                .orElseThrow().secondIsReservedOfAvailable()).as("the gross balance chart keeps its own words").isFalse();
    }

    // ----- the caption's lowest and highest come from the solid line only (issue #705)

    private static List<Segment> series(long first, long second) {
        return BalanceSeries.of(List.of(new DayValue(START, first), new DayValue(START.plusDays(1), second)), START.plusDays(2), 1);
    }

    @Test
    void theAvailableAndReservedCaptionTakesItsExtremesFromTheSolidLineOnTheSameScale() {
        LineChart chart = LineChart.ofAvailableAndReserved(series(1_000_000, 900_000), series(20_000, 120_000)).orElseThrow();
        LineChart sameScale = LineChart.of(series(1_000_000, 900_000), series(20_000, 120_000), false).orElseThrow();

        assertThat(chart.lowest()).isEqualTo("€9,000.00");
        assertThat(chart.highest()).isEqualTo("€10,000.00");
        assertThat(chart.paths()).isEqualTo(sameScale.paths());
        assertThat(chart.putInPaths()).isEqualTo(sameScale.putInPaths());
        assertThat(chart.zeroY()).isEqualTo(sameScale.zeroY());
    }

    @Test
    void thePrivateFreeAndReservedCaptionTakesItsExtremesFromTheSolidLineOnTheSameScale() {
        LineChart chart = LineChart.ofPrivateFreeAndReserved(series(1_000_000, 900_000), series(20_000, 120_000)).orElseThrow();
        LineChart sameScale = LineChart.of(series(1_000_000, 900_000), series(20_000, 120_000), false).orElseThrow();

        assertThat(chart.lowest()).isEqualTo("€9,000.00");
        assertThat(chart.highest()).isEqualTo("€10,000.00");
        assertThat(chart.paths()).isEqualTo(sameScale.paths());
        assertThat(chart.putInPaths()).isEqualTo(sameScale.putInPaths());
        assertThat(chart.zeroY()).isEqualTo(sameScale.zeroY());
    }

    @Test
    void aReservedLineAboveTheSolidLineIsNotTheHighestOfTheCaption() {
        LineChart chart = LineChart.ofAvailableAndReserved(series(10_000, 5_000), series(50_000, 50_000)).orElseThrow();

        assertThat(chart.highest()).isEqualTo("€100.00");
        assertThat(chart.lowest()).isEqualTo("€50.00");
        assertThat(ys(chart)).as("the solid line is drawn below the reserved one on the shared scale").containsExactly(88, 100);
        assertThat(chart.putInPaths().get(0)).as("the dashed line is at the top of the shared scale").isEqualTo("M0 0H1V0H2");
    }

    @Test
    void aNegativeSolidLineIsTheCaptionsLowestAndKeepsTheZeroLine() {
        LineChart chart = LineChart.ofAvailableAndReserved(series(-10_000, 5_000), series(0, 0)).orElseThrow();

        assertThat(chart.lowest()).isEqualTo("-€100.00");
        assertThat(chart.highest()).isEqualTo("€50.00");
        assertThat(chart.hasZeroLine()).isTrue();
    }

    @Test
    void aZeroReservedLineDoesNotMakeAZeroLineOrTheLowest() {
        LineChart chart = LineChart.ofAvailableAndReserved(series(10_000, 12_000), series(0, 0)).orElseThrow();

        assertThat(chart.lowest()).isEqualTo("€100.00");
        assertThat(chart.hasZeroLine()).isFalse();
    }

    @Test
    void theSolidLinesLowestStepIsTheCaptionsLowestEvenWhenTheThinnedTableHasNoRowForIt() {
        List<DayValue> values = new ArrayList<>();
        for (int i = 0; i < 730; i++) {
            values.add(new DayValue(START.plusDays(i), i == 10 ? 50_000 : 100_000 + i)); // the low day is not the first of a month
        }
        List<DayValue> reserved = List.of(new DayValue(START, 20_000));
        LocalDate today = START.plusDays(729);

        LineChart chart = LineChart.ofAvailableAndReserved(BalanceSeries.of(values, today, 14), BalanceSeries.of(reserved, today, 14)).orElseThrow();

        assertThat(chart.isThinned()).isTrue();
        assertThat(chart.points()).extracting(LineChart.Point::date).doesNotContain(longDate(START.plusDays(10)));
        assertThat(chart.lowest()).isEqualTo("€500.00");
    }

    @Test
    void theGrossAndReservedAndPutInCaptionsTakeTheirExtremesFromTheSolidLineToo() {
        // issue #707: one rule for every history chart, a dashed line is context; the scale and the dashed line itself do not change
        LineChart gross = LineChart.ofGrossAndReserved(series(1_000_000, 900_000), series(20_000, 120_000)).orElseThrow();
        LineChart putIn = LineChart.of(series(1_000_000, 900_000), series(20_000, 120_000), false).orElseThrow();

        for (LineChart chart : List.of(gross, putIn)) {
            assertThat(chart.lowest()).isEqualTo("€9,000.00");
            assertThat(chart.highest()).isEqualTo("€10,000.00");
        }
        assertThat(gross.putInPaths()).isEqualTo(putIn.putInPaths());
    }

    @Test
    void aSecondLineThatIsNotThereLeavesTheCaptionAsItWas() {
        LineChart chart = LineChart.ofGrossAndReserved(series(1_000_000, 900_000), List.of()).orElseThrow();

        assertThat(chart.lowest()).isEqualTo("€9,000.00");
        assertThat(chart.highest()).isEqualTo("€10,000.00");
    }
}
