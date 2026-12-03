package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Scope;
import finances.categories.BudgetProgress;
import finances.categories.BudgetService.BudgetRow;
import finances.categories.Category;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The one word of a budget row (issue #312), on plain values: no web layer, no database. Fictional amounts only. */
class BudgetViewsTest {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11); // 30 days
    private static final Category GROCERIES = new Category(10, "Groceries", Scope.PRIVATE, false);

    private static BudgetViews.RowView row(long spent, LocalDate today, boolean current) {
        BudgetProgress progress = BudgetProgress.of(spent, 40_000, 80, NOVEMBER, today);
        return BudgetViews.row(new BudgetRow(GROCERIES, progress, List.of()), current, BudgetProgress.monthElapsedPercent(NOVEMBER, today));
    }

    @Test
    void aBudgetThatIsNeitherNearNorOverIsOnTrackUnlessSpendingRunsAheadOfTheMonth() {
        BudgetViews.RowView onTrack = row(10_000, LocalDate.of(2026, 11, 15), true);
        assertThat(onTrack.wordKey()).isEqualTo("budgets.state.onTrack");
        assertThat(onTrack.wordClass()).isEqualTo("on-track");

        BudgetViews.RowView ahead = row(10_000, LocalDate.of(2026, 11, 5), true);
        assertThat(ahead.wordKey()).as("not near, but faster than the days").isEqualTo("budgets.pace.ahead");
        assertThat(ahead.wordClass()).isEqualTo("ahead");
    }

    @Test
    void nearAndOverKeepTheirOwnWordsAndAPastMonthNeverSaysOnTrack() {
        assertThat(row(32_000, LocalDate.of(2026, 11, 25), true).wordKey()).isEqualTo("budgets.state.near");
        assertThat(row(41_000, LocalDate.of(2026, 11, 25), true).wordKey()).isEqualTo("budgets.state.over");
        assertThat(row(10_000, LocalDate.of(2026, 12, 3), false).wordKey()).isEqualTo("budgets.past.under");
        assertThat(row(41_000, LocalDate.of(2026, 12, 3), false).wordKey()).isEqualTo("budgets.past.over");
        assertThat(row(10_000, LocalDate.of(2026, 12, 3), false).hasMonthMark()).isFalse();
    }

    @Test
    void theBarIsCappedAndTheColourIsTheCategorys() {
        BudgetViews.RowView over = row(90_000, LocalDate.of(2026, 11, 25), true);
        assertThat(over.bar()).isEqualTo(100);
        assertThat(over.colourClass()).isEqualTo(finances.categories.CategoryColour.cssClass(10));
        assertThat(over.monthMark()).isEqualTo(83);
    }
}
