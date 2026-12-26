package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.SuggestedLimits.Facts;
import finances.money.SuggestedLimits.Result;
import finances.money.SuggestedLimits.Suggestion;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The limits suggested from what is usually spent, on plain values. Fictional data only. */
class SuggestedLimitsTest {

    private static final YearMonth JUNE = YearMonth.of(2026, 6);

    /** The amounts of the months before June, the latest first. */
    private static Map<YearMonth, Long> months(long... cents) {
        Map<YearMonth, Long> months = new HashMap<>();
        for (int back = 1; back <= cents.length; back++) {
            months.put(JUNE.minusMonths(back), cents[back - 1]);
        }
        return months;
    }

    @Test
    void theUsualMonthIsTheAverageOfTheWholeMonthsBeforeAndTheRunningOneDoesNotCount() {
        Map<YearMonth, Long> spent = months(30_000, 20_000, 40_000, 99_999);
        spent.put(JUNE, 90_000L);

        Result result = SuggestedLimits.of(JUNE, 3, List.of(new Facts(1, "Groceries", spent, Map.of())));

        assertThat(result.months()).isEqualTo(3);
        assertThat(result.suggestions()).containsExactly(new Suggestion(1, "Groceries", 30_000, 0, true));
    }

    @Test
    void theRegularOnesComeFirstAndThenTheLargest() {
        Result result = SuggestedLimits.of(JUNE, 4, List.of(new Facts(1, "Eating out", months(5_000, 5_000, 0, 0), Map.of()),
                new Facts(2, "Travel", months(90_000, 0, 0, 0), Map.of()), new Facts(3, "Groceries", months(30_000, 30_000, 30_000, 30_000), Map.of())));

        assertThat(result.suggestions()).extracting(Suggestion::name).containsExactly("Groceries", "Eating out", "Travel");
        assertThat(result.suggestions()).extracting(Suggestion::regular).as("half of the months is enough").containsExactly(true, true, false);
    }

    @Test
    void smallCategoriesRefundsAndCategoriesThatAreMostlyBillsAreLeftOut() {
        Result result = SuggestedLimits.of(JUNE, 2, List.of(new Facts(1, "Gifts", months(999, 999), Map.of()), new Facts(2, "Health", months(-5_000, 1_000), Map.of()),
                new Facts(3, "Housing", months(100_000, 100_000), months(95_000, 95_000)), new Facts(4, "Half", months(20_000, 20_000), months(10_000, 10_000)),
                new Facts(5, "Leisure", months(8_000, 8_000), months(3_000, 3_000))));

        assertThat(result.suggestions()).containsExactly(new Suggestion(5, "Leisure", 8_000, 3_000, true));
        assertThat(result.mostlyBills()).containsExactly("Housing", "Half");
    }

    @Test
    void withoutAWholeMonthThereIsNothingToGoBy() {
        Result result = SuggestedLimits.of(JUNE, 0, List.of(new Facts(1, "Groceries", months(30_000), Map.of())));
        assertThat(result.suggestions()).isEmpty();
        assertThat(result.mostlyBills()).isEmpty();
    }

    @Test
    void anAimLowersTheEverydayPartOnlyAndTheLimitIsRoundedUp() {
        Suggestion plain = new Suggestion(1, "Groceries", 31_240, 0, true);
        assertThat(plain.limitCents(0)).isEqualTo(32_000);
        assertThat(plain.limitCents(10)).as("281.16").isEqualTo(29_000);
        assertThat(plain.limitCents(20)).as("249.92").isEqualTo(25_000);
        assertThat(new Suggestion(2, "Leisure", 8_000, 3_000, true).limitCents(20)).as("30.00 of bills and 40.00 of 50.00").isEqualTo(7_000);
    }

    @Test
    void theStepOfTheRoundingGrowsWithTheAmount() {
        assertThat(SuggestedLimits.roundUp(1_001)).isEqualTo(1_100);
        assertThat(SuggestedLimits.roundUp(4_999)).isEqualTo(5_000);
        assertThat(SuggestedLimits.roundUp(5_001)).isEqualTo(5_500);
        assertThat(SuggestedLimits.roundUp(20_001)).isEqualTo(21_000);
        assertThat(SuggestedLimits.roundUp(20_000)).isEqualTo(20_000);
    }
}
