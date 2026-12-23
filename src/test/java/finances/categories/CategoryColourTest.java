package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The colour of a category follows its id, without a database or Spring. */
class CategoryColourTest {

    @Test
    void theFirstEightCategoriesTakeTheEightColoursInOrder() {
        for (int id = 1; id <= 8; id++) {
            assertThat(CategoryColour.slot(id)).isEqualTo(id);
        }
    }

    @Test
    void laterCategoriesShareTheColoursOfTheFirstEight() {
        assertThat(CategoryColour.slot(9)).isEqualTo(1);
        assertThat(CategoryColour.slot(16)).isEqualTo(8);
        assertThat(CategoryColour.slot(17)).isEqualTo(1);
    }

    @Test
    void theSameIdAlwaysGivesTheSameSlot() {
        assertThat(CategoryColour.slot(42)).isEqualTo(CategoryColour.slot(42));
    }

    @Test
    void anIdBelowOneStillGivesASlotFromOneToEight() {
        for (long id : new long[] {0, -1, -8, -9, Long.MIN_VALUE, Long.MAX_VALUE}) {
            assertThat(CategoryColour.slot(id)).isBetween(1, 8);
        }
    }

    @Test
    void theCssClassNamesTheSlot() {
        assertThat(CategoryColour.cssClass(3)).isEqualTo("cat-3");
        assertThat(CategoryColour.cssClass(8)).isEqualTo("cat-8");
        assertThat(CategoryColour.cssClass(9)).as("shares the colour of 1, in another shape").isEqualTo("cat-1 cat-alt");
        assertThat(CategoryColour.cssClass(10)).isEqualTo("cat-2 cat-alt");
    }
}
