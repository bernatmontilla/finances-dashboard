package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import finances.categories.Suggestions.Candidate;
import finances.categories.Suggestions.Suggestion;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Picking the suggestion for an inbox row from the categories of earlier rows of its counterparty (issue #310). Pure. Fictional data only. */
class SuggestionsTest {

    private static Candidate active(long id, String name) {
        return new Candidate(id, name, false);
    }

    private static Candidate archived(long id, String name) {
        return new Candidate(id, name, true);
    }

    @Test
    void theNewestRowGivesTheSuggestionWhateverHowItGotItsCategory() {
        Suggestion picked = Suggestions.pick(List.of(active(1, "Groceries"), active(1, "Groceries"))).orElseThrow();

        assertThat(picked.categoryId()).isEqualTo(1);
        assertThat(picked.name()).isEqualTo("Groceries");
        assertThat(picked.hasAlso()).isFalse();
    }

    @Test
    void aNextRowWithAnotherCategorySetsAlsoAndTheSameCategoryDoesNot() {
        Suggestion differs = Suggestions.pick(List.of(active(2, "Eating out"), active(1, "Groceries"), active(2, "Eating out"))).orElseThrow();
        Suggestion same = Suggestions.pick(List.of(active(2, "Eating out"), active(2, "Eating out"), active(1, "Groceries"))).orElseThrow();

        assertThat(differs.categoryId()).isEqualTo(2);
        assertThat(differs.alsoId()).isEqualTo(1);
        assertThat(differs.alsoName()).isEqualTo("Groceries");
        assertThat(same.categoryId()).isEqualTo(2);
        assertThat(same.alsoId()).isNull();
        assertThat(same.alsoName()).isNull();
    }

    @Test
    void aRowWithAnArchivedCategoryIsPassedOverAndAnOlderRowIsUsed() {
        Suggestion picked = Suggestions.pick(List.of(archived(3, "Old"), active(1, "Groceries"), archived(4, "Older"), active(2, "Eating out")))
                .orElseThrow();

        assertThat(picked.categoryId()).isEqualTo(1);
        assertThat(picked.alsoId()).as("an archived category is not offered as 'also' either").isEqualTo(2);
    }

    @Test
    void onlyArchivedHistoryOrNoHistoryGivesNoSuggestion() {
        assertThat(Suggestions.pick(List.of(archived(3, "Old"), archived(4, "Older")))).isEmpty();
        assertThat(Suggestions.pick(List.of())).isEmpty();
    }
}
