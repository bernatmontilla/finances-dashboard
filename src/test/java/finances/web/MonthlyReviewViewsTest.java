package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.MonthlyReview;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The scale of the spending bars of the monthly review (issue #314), without the web layer. Fictional data only. */
class MonthlyReviewViewsTest {

    private static MonthlyReview.Line line(Long id, String name, long spent, OptionalLong average) {
        return new MonthlyReview.Line(id, name, false, spent, average, OptionalLong.empty());
    }

    @Test
    void theScaleIsTheLargestSpentOrAverageOfAnyLineNoCategoryIncluded() {
        List<MonthlyReview.Line> lines = List.of(line(1L, "Groceries", 100_00, OptionalLong.of(30_00)), line(2L, "Energy", 20_00, OptionalLong.of(250_00)));
        MonthlyReview.Line none = line(null, "No category", 5_00, OptionalLong.empty());

        assertThat(MonthlyReviewViews.scale(lines, none)).as("an average can be the widest").isEqualTo(250_00);
        assertThat(MonthlyReviewViews.scale(List.of(), line(null, "No category", 400_00, OptionalLong.empty()))).as("no category too").isEqualTo(400_00);
        assertThat(MonthlyReviewViews.scale(List.of(), line(null, "No category", 0, OptionalLong.empty()))).isZero();
    }

    @Test
    void theWidestBarIs100AndASmallAmountIsNeverZeroWide() {
        long scale = MonthlyReviewViews.scale(List.of(line(1L, "Groceries", 100_00, OptionalLong.of(30_00))), line(null, "No category", 1, OptionalLong.empty()));

        assertThat(YearlyReviewViews.bar(100_00, scale)).isEqualTo(100);
        assertThat(YearlyReviewViews.bar(30_00, scale)).isEqualTo(30);
        assertThat(YearlyReviewViews.bar(1, scale)).as("a cent is still drawn").isEqualTo(1);
        assertThat(YearlyReviewViews.bar(0, scale)).isZero();
        assertThat(YearlyReviewViews.bar(-20_00, scale)).as("a refund above the spending draws nothing").isZero();
    }

    @Test
    void aPaymentThatCountsForAnotherMonthNamesTheMonthInWords() {
        var received = new finances.accounts.IncomeMonth.Received(7, java.time.LocalDate.of(2026, 12, 2), "Example Client BV", 1, "Everyday",
                finances.money.Money.eur(10_000), java.time.YearMonth.of(2026, 11), false);

        assertThat(MonthlyReviewViews.row(received, true).counted()).isEqualTo("November 2026");
        assertThat(MonthlyReviewViews.row(received, false).counted()).isNull();
    }
}
