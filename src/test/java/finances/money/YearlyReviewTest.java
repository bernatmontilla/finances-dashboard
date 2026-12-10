package finances.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.MonthlyReview.AccountFacts;
import finances.money.MonthlyReview.CategoryFacts;
import finances.money.YearlyReview.Before;
import finances.money.YearlyReview.Facts;
import finances.money.YearlyReview.Result;
import finances.money.YearlyReview.SourceFacts;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The calculations of the yearly review without a clock, a database or the web layer (issue #121). Fictional data only. */
class YearlyReviewTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Amsterdam");
    private static final Instant AFTER = Instant.parse("2027-01-02T08:00:00Z");

    private static YearMonth ym(int year, int month) {
        return YearMonth.of(year, month);
    }

    /** One category's spending: {@code values} are for January of {@code year} on, one per month. */
    private static CategoryFacts category(long id, String name, int year, long... values) {
        Map<YearMonth, Long> spent = new HashMap<>();
        for (int i = 0; i < values.length; i++) {
            spent.put(ym(year, i + 1), values[i]);
        }
        return new CategoryFacts(id, name, false, spent);
    }

    private static CategoryFacts merge(long id, String name, CategoryFacts... parts) {
        Map<YearMonth, Long> spent = new HashMap<>();
        for (CategoryFacts part : parts) {
            spent.putAll(part.spentByMonth());
        }
        return new CategoryFacts(id, name, false, spent);
    }

    private static CategoryFacts none() {
        return new CategoryFacts(null, "No category", false, Map.of());
    }

    private static Map<YearMonth, Long> income(int year, long... values) {
        Map<YearMonth, Long> income = new HashMap<>();
        for (int i = 0; i < values.length; i++) {
            income.put(ym(year, i + 1), values[i]);
        }
        return income;
    }

    private static AccountFacts current() {
        return new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(AFTER), Optional.of(LocalDate.of(2024, 1, 3)));
    }

    private static Facts facts(int year, YearMonth last, Optional<YearMonth> start, List<CategoryFacts> categories, Map<YearMonth, Long> income) {
        return new Facts(year, last, start, categories, none(), income, List.of(), Map.of(), List.of(current()), ZONE);
    }

    private static Result fullYear(long... spent) {
        long[] income = new long[12];
        java.util.Arrays.fill(income, 3000_00L);
        return YearlyReview.review(facts(2026, ym(2026, 12), Optional.of(ym(2024, 1)), List.of(category(1, "Groceries", 2026, spent)),
                income(2026, income)));
    }

    // ----- totals

    @Test
    void aFictionalYearAddsUpMonthByMonth() {
        // Corner Grocery and Example Energy under two categories, rent (Example Landlord) under a third; income from Example Client BV.
        CategoryFacts groceries = category(1, "Groceries", 2026, 200_00, 220_00, 180_00, 200_00, 200_00, 200_00, 200_00, 200_00, 200_00, 200_00,
                200_00, 200_00);
        CategoryFacts housing = category(2, "Housing", 2026, 900_00, 900_00, 900_00, 900_00, 900_00, 900_00, 900_00, 900_00, 900_00, 900_00,
                900_00, 900_00);
        long[] pay = new long[12];
        java.util.Arrays.fill(pay, 2500_00L);
        Result result = YearlyReview.review(facts(2026, ym(2026, 12), Optional.of(ym(2025, 1)), List.of(groceries, housing), income(2026, pay)));

        assertThat(result.countedMonths()).isEqualTo(12);
        assertThat(result.months()).hasSize(12);
        assertThat(result.months().get(0).spentCents()).isEqualTo(1100_00);
        assertThat(result.months().get(1).spentCents()).isEqualTo(1120_00);
        assertThat(result.months().get(2).spentCents()).isEqualTo(1080_00);
        assertThat(result.incomeCents()).isEqualTo(30000_00);
        assertThat(result.spentCents()).isEqualTo(13200_00);
        assertThat(result.savingsCents()).isEqualTo(30000_00 - 13200_00);
        assertThat(result.savingsPercent()).hasValue(56);
        assertThat(result.yearOver()).isTrue();
        assertThat(result.incomplete()).isFalse();
    }

    @Test
    void theYearsSpendingIsTheSumOfTheMonthsAndOfTheCategories() {
        Result result = fullYear(100_00, 200_00, 300_00, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        assertThat(result.spentCents()).isEqualTo(600_00);
        assertThat(result.categories()).singleElement().satisfies(line -> assertThat(line.spentCents()).isEqualTo(600_00));
    }

    @Test
    void eachCategoryHasOneEntryPerListedMonthEmptyBeforeTheHistoryAndZeroWithoutSpending() {
        // History starts in November: only November and December count. Groceries spent in both, Gym in December only, nothing uncategorised.
        CategoryFacts groceries = category(1, "Groceries", 2026, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 100_00, 300_00);
        CategoryFacts gym = category(3, "Gym", 2026, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 25_00);
        CategoryFacts nothing = new CategoryFacts(null, "No category", false, Map.of(ym(2026, 12), 7_00L));
        Result result = YearlyReview.review(new Facts(2026, ym(2026, 12), Optional.of(ym(2026, 11)), List.of(groceries, gym), nothing,
                income(2026), List.of(), Map.of(), List.of(current()), ZONE));

        for (YearlyReview.Line line : result.categories()) {
            assertThat(line.monthsCents()).hasSize(result.months().size());
            assertThat(line.monthsCents().subList(0, 10)).as(line.name()).allSatisfy(month -> assertThat(month).isEmpty());
        }
        YearlyReview.Line grocery = result.categories().get(0);
        assertThat(grocery.monthsCents().subList(10, 12)).containsExactly(OptionalLong.of(100_00), OptionalLong.of(300_00));
        YearlyReview.Line gymLine = result.categories().get(1);
        assertThat(gymLine.monthsCents().subList(10, 12)).as("a counted month without spending is 0, not empty")
                .containsExactly(OptionalLong.of(0), OptionalLong.of(25_00));
        assertThat(result.noCategory().monthsCents().get(11)).hasValue(7_00);
        for (YearlyReview.Line line : java.util.stream.Stream.concat(result.categories().stream(), java.util.stream.Stream.of(result.noCategory())).toList()) {
            assertThat(line.monthsCents().stream().mapToLong(month -> month.orElse(0)).sum()).as(line.name()).isEqualTo(line.spentCents());
        }
    }

    @Test
    void aYearThatIsNotOverListsOnlyTheMonthsThatAreOver() {
        Result result = YearlyReview.review(facts(2026, ym(2026, 3), Optional.of(ym(2026, 1)),
                List.of(category(1, "Groceries", 2026, 10_00, 20_00, 30_00)), income(2026)));

        assertThat(result.categories().get(0).monthsCents()).hasSize(3).containsExactly(OptionalLong.of(10_00), OptionalLong.of(20_00),
                OptionalLong.of(30_00));
    }

    @Test
    void negativeSavingsTruncateTowardZero() {
        // income 300.00, spending 400.01: savings -100.01, -33.336...% is shown as -33 (cut off, not rounded to -34).
        Result result = YearlyReview.review(facts(2026, ym(2026, 1), Optional.of(ym(2026, 1)),
                List.of(category(1, "Groceries", 2026, 400_01)), income(2026, 300_00)));

        assertThat(result.savingsCents()).isEqualTo(-100_01);
        assertThat(result.savingsPercent()).hasValue(-33);
    }

    @Test
    void noIncomeGivesNoPercent() {
        Result result = YearlyReview.review(facts(2026, ym(2026, 2), Optional.of(ym(2026, 1)),
                List.of(category(1, "Groceries", 2026, 10_00, 20_00)), Map.of()));

        assertThat(result.savingsCents()).isEqualTo(-30_00);
        assertThat(result.savingsPercent()).isEmpty();
        assertThat(result.hasIncome()).isFalse();
    }

    @Test
    void overflowPropagatesInsteadOfWrapping() {
        CategoryFacts huge = category(1, "Groceries", 2026, Long.MAX_VALUE, 1);
        Facts facts = facts(2026, ym(2026, 2), Optional.of(ym(2026, 1)), List.of(huge), Map.of());

        assertThatThrownBy(() -> YearlyReview.review(facts)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void aMonthWithoutAnyRowIsZeroAndNoCategoryIsInTheTotal() {
        CategoryFacts noCategory = new CategoryFacts(null, "No category", false, Map.of(ym(2026, 2), 50_00L));
        Facts facts = new Facts(2026, ym(2026, 2), Optional.of(ym(2026, 1)), List.of(category(1, "Groceries", 2026, 10_00)), noCategory,
                Map.of(), List.of(), Map.of(), List.of(), ZONE);

        Result result = YearlyReview.review(facts);

        assertThat(result.months().get(0).spentCents()).isEqualTo(10_00);
        assertThat(result.months().get(1).spentCents()).isEqualTo(50_00);
        assertThat(result.noCategory().spentCents()).isEqualTo(50_00);
        assertThat(result.spentCents()).isEqualTo(60_00);
    }

    // ----- furthest above and below

    @Test
    void theFurthestMonthsAreAgainstTheYearsAverage() {
        // 12 months: ten of 100.00, one of 400.00, one of 40.00: sum 1440.00, average 120.00.
        Result result = fullYear(100_00, 400_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 40_00);

        assertThat(result.averageSpentCents()).hasValue(120_00);
        assertThat(result.above()).hasValueSatisfying(f -> {
            assertThat(f.month()).isEqualTo(ym(2026, 2));
            assertThat(f.differenceCents()).isEqualTo(280_00);
        });
        assertThat(result.below()).hasValueSatisfying(f -> {
            assertThat(f.month()).isEqualTo(ym(2026, 12));
            assertThat(f.differenceCents()).isEqualTo(-80_00);
        });
    }

    @Test
    void aTieGoesToTheEarlierMonth() {
        Result result = fullYear(300_00, 100_00, 300_00, 100_00, 200_00, 200_00, 200_00, 200_00, 200_00, 200_00, 200_00, 200_00);

        assertThat(result.above().orElseThrow().month()).isEqualTo(ym(2026, 1));
        assertThat(result.below().orElseThrow().month()).isEqualTo(ym(2026, 2));
    }

    @Test
    void oneCountedMonthShowsNeither() {
        Result result = YearlyReview.review(facts(2026, ym(2026, 1), Optional.of(ym(2026, 1)),
                List.of(category(1, "Groceries", 2026, 100_00)), income(2026, 500_00)));

        assertThat(result.countedMonths()).isEqualTo(1);
        assertThat(result.averageSpentCents()).hasValue(100_00);
        assertThat(result.above()).isEmpty();
        assertThat(result.below()).isEmpty();
    }

    @Test
    void allMonthsEqualShowsNeither() {
        Result result = fullYear(100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00, 100_00);

        assertThat(result.above()).isEmpty();
        assertThat(result.below()).isEmpty();
    }

    @Test
    void aMonthBeforeTheHistoryIsNotAZeroInTheAverage() {
        // History starts in November: only November and December count, the ten months before are "no data".
        Result result = YearlyReview.review(facts(2026, ym(2026, 12), Optional.of(ym(2026, 11)),
                List.of(category(1, "Groceries", 2026, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 100_00, 300_00)), income(2026)));

        assertThat(result.countedMonths()).isEqualTo(2);
        assertThat(result.months().get(0).counted()).isFalse();
        assertThat(result.months().get(10).counted()).isTrue();
        assertThat(result.averageSpentCents()).hasValue(200_00);
        assertThat(result.firstCounted()).hasValue(ym(2026, 11));
        assertThat(result.startsIn()).hasValue(ym(2026, 11));
        assertThat(result.above().orElseThrow().month()).isEqualTo(ym(2026, 12));
        assertThat(result.below().orElseThrow().month()).isEqualTo(ym(2026, 11));
    }

    // ----- the year before

    @Test
    void aYearSoFarIsComparedWithTheSameMonthsOfTheYearBefore() {
        // 2026 so far: January to March. The year before had a big December that must not be in the comparison.
        CategoryFacts groceries = merge(1, "Groceries", category(1, "Groceries", 2025, 100_00, 100_00, 100_00, 0, 0, 0, 0, 0, 0, 0, 0, 900_00),
                category(1, "Groceries", 2026, 150_00, 150_00, 150_00));
        Result result = YearlyReview.review(facts(2026, ym(2026, 3), Optional.of(ym(2025, 1)), List.of(groceries), Map.of()));

        assertThat(result.before()).isEqualTo(Before.COMPARED);
        assertThat(result.yearOver()).isFalse();
        assertThat(result.categories()).singleElement().satisfies(line -> {
            assertThat(line.spentCents()).isEqualTo(450_00);
            assertThat(line.previousCents()).hasValue(300_00);
            assertThat(line.differenceCents()).hasValue(150_00);
        });
    }

    @Test
    void aCategorySpentOnlyInTheYearBeforeIsStillListed() {
        CategoryFacts gym = category(3, "Gym", 2025, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00, 30_00);
        CategoryFacts groceries = category(1, "Groceries", 2026, 100_00, 100_00);
        Result result = YearlyReview.review(facts(2026, ym(2026, 2), Optional.of(ym(2025, 1)), List.of(gym, groceries), Map.of()));

        assertThat(result.categories()).extracting(YearlyReview.Line::name).containsExactly("Groceries", "Gym");
        YearlyReview.Line line = result.categories().get(1);
        assertThat(line.spentCents()).isZero();
        assertThat(line.previousCents()).hasValue(60_00);
        assertThat(line.differenceCents()).hasValue(-60_00);
    }

    @Test
    void historyStartingInsideTheYearBeforeIsNotAComparison() {
        CategoryFacts groceries = merge(1, "Groceries", category(1, "Groceries", 2025, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 100_00, 100_00),
                category(1, "Groceries", 2026, 200_00, 200_00));
        Result result = YearlyReview.review(facts(2026, ym(2026, 2), Optional.of(ym(2025, 11)), List.of(groceries), Map.of()));

        assertThat(result.before()).isEqualTo(Before.PARTLY);
        assertThat(result.beforeFrom()).hasValue(ym(2025, 11));
        assertThat(result.compared()).isFalse();
        assertThat(result.categories()).singleElement().satisfies(line -> {
            assertThat(line.previousCents()).isEmpty();
            assertThat(line.differenceCents()).isEmpty();
        });
    }

    @Test
    void noHistoryInTheYearBeforeSaysSo() {
        Result inside = YearlyReview.review(facts(2025, ym(2025, 12), Optional.of(ym(2025, 7)),
                List.of(category(1, "Groceries", 2025, 0, 0, 0, 0, 0, 0, 100_00)), Map.of()));
        Result empty = YearlyReview.review(facts(2025, ym(2025, 12), Optional.empty(), List.of(), Map.of()));

        assertThat(inside.before()).isEqualTo(Before.NONE);
        assertThat(inside.startsIn()).hasValue(ym(2025, 7));
        assertThat(inside.countedMonths()).isEqualTo(6);
        assertThat(empty.before()).isEqualTo(Before.NONE);
        assertThat(empty.hasCounted()).isFalse();
        assertThat(empty.months()).allMatch(row -> !row.counted());
    }

    @Test
    void historyStartingAfterTheLastMonthCountsNothing() {
        Result result = YearlyReview.review(facts(2026, ym(2026, 3), Optional.of(ym(2026, 6)), List.of(category(1, "Groceries", 2026, 100_00)),
                income(2026, 100_00)));

        assertThat(result.hasCounted()).isFalse();
        assertThat(result.spentCents()).isZero();
        assertThat(result.incomplete()).isFalse();
    }

    // ----- income per source

    @Test
    void incomeSourcesAreSummedOverTheCountedMonths() {
        SourceFacts client = new SourceFacts("Example Client BV", Map.of(ym(2026, 1), 1000_00L, ym(2026, 2), 1000_00L),
                Map.of(ym(2026, 1), 1000_00L, ym(2026, 2), 900_00L), 7);
        SourceFacts gift = new SourceFacts("Gift", Map.of(), Map.of(ym(2026, 2), 50_00L));
        Facts facts = new Facts(2026, ym(2026, 2), Optional.of(ym(2026, 1)), List.of(), none(), income(2026, 1000_00, 975_00),
                List.of(client, gift), Map.of(ym(2026, 2), 25_00L), List.of(), ZONE);

        Result result = YearlyReview.review(facts);

        assertThat(result.sources()).hasSize(2);
        assertThat(result.sources().get(0).expectedCents()).isEqualTo(OptionalLong.of(2000_00));
        assertThat(result.sources().get(0).receivedCents()).isEqualTo(1900_00);
        assertThat(result.sources().get(0).id()).as("the id of the source goes with its line (issue #576)").isEqualTo(7);
        assertThat(result.sources().get(1).id()).as("a source without an id has none").isZero();
        assertThat(result.sources().get(1).expectedCents()).isEmpty();
        assertThat(result.sources().get(1).receivedCents()).isEqualTo(50_00);
        assertThat(result.otherIncomeCents()).isEqualTo(25_00);
        assertThat(result.incomeCents()).isEqualTo(1975_00);
    }

    // ----- incomplete data

    @Test
    void anAccountThatStartsLateOrIsStaleMakesTheYearIncomplete() {
        AccountFacts late = new AccountFacts(2, "Savings", Optional.empty(), Optional.of(AFTER), Optional.of(LocalDate.of(2026, 5, 3)));
        Facts facts = new Facts(2026, ym(2026, 12), Optional.of(ym(2026, 1)), List.of(), none(), Map.of(), List.of(), Map.of(),
                List.of(current(), late), ZONE);

        Result result = YearlyReview.review(facts);

        assertThat(result.incomplete()).isTrue();
        assertThat(result.gaps()).singleElement().satisfies(gap -> {
            assertThat(gap.why()).isEqualTo(MonthlyReview.Why.STARTS_LATE);
            assertThat(gap.accountName()).isEqualTo("Savings");
        });
    }

    @Test
    void anAccountThatStartsInsideTheYearBeforeMakesTheComparisonIncomplete() {
        AccountFacts late = new AccountFacts(2, "Savings", Optional.empty(), Optional.of(AFTER), Optional.of(LocalDate.of(2025, 6, 1)));
        Facts facts = new Facts(2026, ym(2026, 3), Optional.of(ym(2024, 1)), List.of(category(1, "Groceries", 2026, 100_00)), none(), Map.of(),
                List.of(), Map.of(), List.of(current(), late), ZONE);

        Result result = YearlyReview.review(facts);

        assertThat(result.before()).isEqualTo(Before.COMPARED);
        assertThat(result.beforeIncomplete()).isTrue();
        assertThat(result.beforeGaps()).singleElement().satisfies(gap -> assertThat(gap.accountName()).isEqualTo("Savings"));
        assertThat(result.gaps()).as("the reviewed year itself is complete").isEmpty();
    }

    @Test
    void aCompleteYearBeforeHasNoGap() {
        Result result = YearlyReview.review(facts(2026, ym(2026, 3), Optional.of(ym(2024, 1)), List.of(), Map.of()));

        assertThat(result.before()).isEqualTo(Before.COMPARED);
        assertThat(result.beforeIncomplete()).isFalse();
    }
}
