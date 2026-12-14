package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Which categories the digits of the review inbox stand for (issue #403). No database. */
class MostUsedTest {

    private static Category category(long id, String name, Scope scope, boolean archived) {
        return new Category(id, name, scope, archived);
    }

    @Test
    void rankedByRowsThenByNameThenId() {
        List<Category> all = List.of(category(1, "Groceries", null, false), category(2, "Energy", null, false), category(3, "Cinema", null, false),
                category(4, "cafe", null, false), category(5, "Cafe", null, false));

        List<Category> top = MostUsed.top(all, Map.of(2L, 10L, 3L, 4L, 4L, 4L, 5L, 4L), Scope.PRIVATE);

        assertThat(top).extracting(Category::id).containsExactly(2L, 4L, 5L, 3L, 1L);
    }

    @Test
    void onlyActiveCategoriesThatFitTheScope() {
        List<Category> all = List.of(category(1, "Private only", Scope.PRIVATE, false), category(2, "Business only", Scope.BUSINESS, false),
                category(3, "Both", null, false), category(4, "Archived", null, true));
        Map<Long, Long> rows = Map.of(1L, 1L, 2L, 5L, 3L, 2L, 4L, 9L);

        assertThat(MostUsed.top(all, rows, Scope.PRIVATE)).extracting(Category::id).containsExactly(3L, 1L);
        assertThat(MostUsed.top(all, rows, Scope.BUSINESS)).extracting(Category::id).containsExactly(2L, 3L);
    }

    @Test
    void atMostNineAndNoneWhenThereAreNoCategories() {
        List<Category> all = new ArrayList<>();
        for (long id = 1; id <= 12; id++) {
            all.add(category(id, "Category " + (char) ('A' + id), null, false));
        }

        assertThat(MostUsed.top(all, Map.of(), Scope.PRIVATE)).hasSize(9);
        assertThat(MostUsed.top(List.of(), Map.of(), Scope.PRIVATE)).isEmpty();
    }

    // ----- the buttons of the one-at-a-time view (issue #725)

    @Test
    void buttonsAreAtMostSixInTheOrderOfTopAndNineKeysStillStandForNine() {
        List<Category> all = new ArrayList<>();
        for (long id = 1; id <= 12; id++) {
            all.add(category(id, "Category " + (char) ('A' + id), null, false));
        }
        Map<Long, Long> rows = Map.of(7L, 9L, 3L, 5L);

        List<Category> buttons = MostUsed.buttons(all, rows, Scope.PRIVATE, null);

        assertThat(buttons).hasSize(6);
        assertThat(buttons).extracting(Category::id).containsExactlyElementsOf(MostUsed.top(all, rows, Scope.PRIVATE).stream().limit(6).map(Category::id).toList());
        assertThat(MostUsed.top(all, rows, Scope.PRIVATE)).hasSize(9);
    }

    @Test
    void buttonsLeaveOutTheSuggestedArchivedAndOutOfScopeCategoriesAndKeepTheOrder() {
        List<Category> all = List.of(category(1, "Private only", Scope.PRIVATE, false), category(2, "Business only", Scope.BUSINESS, false),
                category(3, "Both", null, false), category(4, "Archived", null, true), category(5, "Suggested", null, false), category(6, "Quiet", null, false));
        Map<Long, Long> rows = Map.of(1L, 3L, 2L, 9L, 3L, 4L, 4L, 9L, 5L, 7L);

        assertThat(MostUsed.buttons(all, rows, Scope.PRIVATE, 5L)).extracting(Category::id).containsExactly(3L, 1L, 6L);
        assertThat(MostUsed.buttons(all, rows, Scope.PRIVATE, null)).extracting(Category::id).containsExactly(5L, 3L, 1L, 6L);
    }

    @Test
    void buttonsAreFewerWhenFewFitAndNoneWhenNothingFits() {
        assertThat(MostUsed.buttons(List.of(category(1, "Only one", null, false)), Map.of(), Scope.PRIVATE, null)).hasSize(1);
        assertThat(MostUsed.buttons(List.of(category(1, "Only one", null, false)), Map.of(), Scope.PRIVATE, 1L)).isEmpty();
        assertThat(MostUsed.buttons(List.of(), Map.of(), Scope.PRIVATE, null)).isEmpty();
        assertThat(MostUsed.buttons(List.of(category(1, "Business only", Scope.BUSINESS, false)), Map.of(), Scope.PRIVATE, null)).isEmpty();
    }
}
