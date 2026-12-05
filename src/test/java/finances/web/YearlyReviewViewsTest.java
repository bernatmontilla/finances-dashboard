package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The small month columns of a category of the yearly review (issue #314), without the web layer. */
class YearlyReviewViewsTest {

    @Test
    void theTallestMonthOfARowIs100HighAndTheOthersAreInProportion() {
        List<YearlyReviewViews.MonthBarView> bars = YearlyReviewViews.monthBars(List.of(OptionalLong.of(100_00), OptionalLong.of(50_00),
                OptionalLong.of(0), OptionalLong.of(1)));

        assertThat(bars).extracting(YearlyReviewViews.MonthBarView::height).containsExactly(100, 50, 1);
        assertThat(bars).extracting(YearlyReviewViews.MonthBarView::y).containsExactly(0, 50, 99);
        assertThat(bars).as("a month keeps its place on the twelve-slot axis, a month without a bar leaves a gap")
                .extracting(YearlyReviewViews.MonthBarView::x).containsExactly(0, 4, 12);
    }

    @Test
    void eachBarNamesItsMonthAndItsAmountForTheTitleOnHover() {
        List<YearlyReviewViews.MonthBarView> bars = YearlyReviewViews.monthBars(List.of(OptionalLong.of(100_00), OptionalLong.empty(),
                OptionalLong.of(1_234_56)));

        assertThat(bars).extracting(YearlyReviewViews.MonthBarView::monthKey).containsExactly("yearlyReview.month.short.1", "yearlyReview.month.short.3");
        assertThat(bars).extracting(YearlyReviewViews.MonthBarView::amount).containsExactly("€100.00", "€1,234.56");
    }

    @Test
    void aMonthNotCountedOrWithARefundDrawsNothing() {
        List<YearlyReviewViews.MonthBarView> bars = YearlyReviewViews.monthBars(List.of(OptionalLong.empty(), OptionalLong.of(-5_00),
                OptionalLong.of(20_00)));

        assertThat(bars).extracting(YearlyReviewViews.MonthBarView::x).containsExactly(8);
        assertThat(bars.get(0).height()).isEqualTo(100);
    }

    @Test
    void aRowWithNothingAboveZeroHasNoBars() {
        assertThat(YearlyReviewViews.monthBars(List.of(OptionalLong.empty(), OptionalLong.of(0), OptionalLong.of(-1)))).isEmpty();
        assertThat(YearlyReviewViews.monthBars(List.of())).isEmpty();
    }
}
