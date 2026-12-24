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

    private static BudgetRow budget(long id, String name, long spent) {
        BudgetProgress progress = BudgetProgress.of(spent, 40_000, 80, NOVEMBER, LocalDate.of(2026, 11, 25));
        return new BudgetRow(new Category(id, name, Scope.PRIVATE, false), progress, List.of());
    }

    @Test
    void todayListsAtMostThreeBudgetsOverFirstThenNearThenTheRest() {
        var month = new finances.categories.BudgetService.BudgetMonth(NOVEMBER, NOVEMBER, List.of(budget(1, "Calm", 1_000), budget(2, "Near one", 33_000),
                budget(3, "Over one", 45_000), budget(4, "Near two", 34_000), budget(5, "Over two", 41_000)), List.of(), java.util.Optional.empty());
        assertThat(BudgetViews.today(month).inView()).extracting(BudgetViews.RowView::name).containsExactly("Over one", "Over two", "Near one");
        assertThat(BudgetViews.today(month).folded()).extracting(BudgetViews.RowView::name).containsExactly("Calm");
    }

    @Test
    void todayFoldsEveryBudgetThatIsOnTrackAndLosesNone() {
        BudgetRow ahead = new BudgetRow(new Category(9, "Ahead", Scope.PRIVATE, false), BudgetProgress.of(10_000, 40_000, 80, NOVEMBER, LocalDate.of(2026, 11, 5)), List.of());
        var month = new finances.categories.BudgetService.BudgetMonth(NOVEMBER, NOVEMBER, List.of(budget(1, "Calm", 1_000), budget(2, "Near one", 33_000),
                budget(6, "Calm two", 2_000), budget(7, "Calm three", 2_000), budget(8, "Calm four", 2_000), ahead), List.of(), java.util.Optional.empty());
        assertThat(BudgetViews.today(month).inView()).extracting(BudgetViews.RowView::name).containsExactly("Near one", "Ahead");
        assertThat(BudgetViews.today(month).folded()).extracting(BudgetViews.RowView::name).containsExactly("Calm", "Calm two", "Calm three", "Calm four");
        assertThat(BudgetViews.today(new finances.categories.BudgetService.BudgetMonth(NOVEMBER, NOVEMBER, List.of(), List.of(), java.util.Optional.empty())).inView()).isEmpty();
    }
}
