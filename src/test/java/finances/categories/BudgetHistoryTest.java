package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.categories.BudgetHistory.Step;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which limit applies in a month, and how merging two categories combines their limits: pure, no database. Fictional amounts only. */
class BudgetHistoryTest {

    private static YearMonth m(String month) {
        return YearMonth.parse(month);
    }

    private static Step from(String month, Long limit) {
        return new Step(m(month), limit);
    }

    @Test
    void theLimitOfAMonthIsTheLatestStepNotAfterIt() {
        List<Step> steps = List.of(from("2026-10", 40000L), from("2026-11", 30000L));

        assertThat(BudgetHistory.limitIn(steps, m("2026-09"))).as("before the first step: no budget").isEmpty();
        assertThat(BudgetHistory.limitIn(steps, m("2026-10"))).hasValue(40000);
        assertThat(BudgetHistory.limitIn(steps, m("2026-11"))).hasValue(30000);
        assertThat(BudgetHistory.limitIn(steps, m("2027-06"))).as("applies in every later month").hasValue(30000);
    }

    @Test
    void theOrderOfTheStepsDoesNotMatter() {
        List<Step> steps = List.of(from("2026-11", 30000L), from("2026-10", 40000L));
        assertThat(BudgetHistory.limitIn(steps, m("2026-10"))).hasValue(40000);
        assertThat(BudgetHistory.limitIn(steps, m("2026-12"))).hasValue(30000);
    }

    @Test
    void aNullLimitRemovesTheBudgetFromThatMonthOn() {
        List<Step> steps = List.of(from("2026-10", 40000L), from("2026-11", 30000L), from("2026-12", null));

        assertThat(BudgetHistory.limitIn(steps, m("2026-11"))).hasValue(30000);
        assertThat(BudgetHistory.limitIn(steps, m("2026-12"))).isEmpty();
        assertThat(BudgetHistory.limitIn(steps, m("2027-03"))).isEmpty();
    }

    @Test
    void aBudgetCanStartAgainAfterItWasRemoved() {
        List<Step> steps = List.of(from("2026-10", 40000L), from("2026-11", null), from("2027-01", 20000L));
        assertThat(BudgetHistory.limitIn(steps, m("2026-12"))).isEmpty();
        assertThat(BudgetHistory.limitIn(steps, m("2027-01"))).hasValue(20000);
    }

    @Test
    void aStepNeverHoldsALimitThatIsNotPositive() {
        assertThatThrownBy(() -> from("2026-10", 0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> from("2026-10", -1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mergingAddsTheLimitsAtEveryBoundaryOfEitherCategory() {
        // Groceries 400.00 from 2026-09 and 300.00 from 2026-11; Shopping 100.00 from 2026-10.
        List<Step> groceries = List.of(from("2026-09", 40000L), from("2026-11", 30000L));
        List<Step> shopping = List.of(from("2026-10", 10000L));

        List<Step> combined = BudgetHistory.combine(groceries, shopping);

        assertThat(combined).containsExactly(from("2026-09", 40000L), from("2026-10", 50000L), from("2026-11", 40000L));
        assertThat(BudgetHistory.limitIn(combined, m("2026-09"))).hasValue(40000);
        assertThat(BudgetHistory.limitIn(combined, m("2026-10"))).hasValue(50000);
        assertThat(BudgetHistory.limitIn(combined, m("2026-11"))).hasValue(40000);
        assertThat(BudgetHistory.limitIn(combined, m("2027-02"))).hasValue(40000);
    }

    @Test
    void aMissingOrRemovedLimitCountsAsNothingAndNothingPlusNothingStaysNothing() {
        List<Step> target = List.of(from("2026-09", 40000L), from("2026-11", null));
        List<Step> merged = List.of(from("2026-10", 10000L), from("2026-12", null));

        List<Step> combined = BudgetHistory.combine(target, merged);

        assertThat(combined).containsExactly(from("2026-09", 40000L), from("2026-10", 50000L), from("2026-11", 10000L), from("2026-12", null));
        assertThat(BudgetHistory.limitIn(combined, m("2026-12"))).isEmpty();
    }

    @Test
    void mergingIntoACategoryWithoutABudgetTakesOverTheOthersLimits() {
        List<Step> shopping = List.of(from("2026-10", 10000L), from("2026-12", null));
        assertThat(BudgetHistory.combine(List.of(), shopping)).containsExactly(from("2026-10", 10000L), from("2026-12", null));
    }

    @Test
    void mergingACategoryWithoutABudgetChangesNothing() {
        List<Step> groceries = List.of(from("2026-09", 40000L));
        assertThat(BudgetHistory.combine(groceries, List.of())).isEqualTo(groceries);
        assertThat(BudgetHistory.combine(List.of(), List.of())).isEmpty();
    }

    @Test
    void aBoundaryBothHaveGivesTheSumOfBothLimits() {
        assertThat(BudgetHistory.combine(List.of(from("2026-10", 40000L)), List.of(from("2026-10", 10000L))))
                .containsExactly(from("2026-10", 50000L));
    }
}
