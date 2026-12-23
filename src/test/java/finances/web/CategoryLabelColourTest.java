package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The colour class of a category's dot is the category's own colour, and only a real category has one (issue #308). */
class CategoryLabelColourTest {

    @Test
    void aCategoryHasTheColourClassOfItsId() {
        assertThat(new CategoryViews.Label(1L, "Groceries", false, "hand", null, false).colourClass()).isEqualTo("cat-1");
        assertThat(new CategoryViews.Label(10L, "Energy", false, "rule", 3L, false).colourClass()).isEqualTo("cat-2 cat-alt");
    }

    @Test
    void noCategoryNoneByHandAndASplitHaveNoColour() {
        assertThat(CategoryViews.label(null).colourClass()).isNull();
        assertThat(new CategoryViews.Label(null, null, false, "handNone", null, false).colourClass()).isNull();
        assertThat(new CategoryViews.Label(null, null, false, "split", null, false).colourClass()).isNull();
    }
}
